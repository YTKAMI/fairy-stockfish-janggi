// 장기 데이터 공장 (네이티브) — Fairy-Stockfish 자가대국으로 학습 데이터(.npz) 생성
// PC 의 nn/gen_data.py 와 같은 규칙·같은 형식 (boards/side/move/score/result).
//
// 사용: gen <fairy-stockfish> <nnue> <출력폴더> <워커 수> <노드 수> [시드] [몇 판마다 저장] [해시MB] [캐시 파일]
// 표준입력: 'q' 또는 입력 닫힘 → 두던 판을 마치고 저장한 뒤 종료
// 표준출력 (한 줄씩):
//   R <워커>                     워커 준비 완료
//   G <국면 수> <결과(1 초승/-1 한승)> <수 수> <끝난 이유>   한 판 끝
//   F <파일 경로> <국면 수>       파일 저장
//   E <메시지>                   오류
//   N <워커> <노드 수> <탐색 마이크로초>  10수 동안 엔진이 읽은 양 (속도 진단)
//   U nnue <파일> | U classical  엔진이 신경망을 쓰는지 (워커 0 이 한 번)
//   C <개수>                     불러온 초반 캐시 국면 수 /  H <재사용 수> <캐시 크기>  끝날 때
//   D                            모두 끝
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#endif
#include "rules.h"

#include <atomic>
#include <chrono>
#include <csignal>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>

#include <zlib.h>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#else
#include <fcntl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

#ifdef _WIN32
#include <shellapi.h>
static std::wstring WS(const std::string& u) {
    int n = MultiByteToWideChar(CP_UTF8, 0, u.c_str(), -1, nullptr, 0);
    std::wstring w(n > 0 ? n - 1 : 0, L'\0');
    if (n > 1) MultiByteToWideChar(CP_UTF8, 0, u.c_str(), -1, &w[0], n);
    return w;
}
static std::string U8(const wchar_t* w) {
    int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
    std::string s(n > 0 ? n - 1 : 0, '\0');
    if (n > 1) WideCharToMultiByte(CP_UTF8, 0, w, -1, &s[0], n, nullptr, nullptr);
    return s;
}
static FILE* fopen_u8(const std::string& p, const char* mode) { return _wfopen(WS(p).c_str(), WS(mode).c_str()); }
static int remove_u8(const std::string& p) { return _wremove(WS(p).c_str()); }
#else
static FILE* fopen_u8(const std::string& p, const char* mode) { return fopen(p.c_str(), mode); }
static int remove_u8(const std::string& p) { return remove(p.c_str()); }
#endif
#ifdef _WIN32
#define SHARD_FMT "shard_pc_%u_%02d_%04d_%ld.npz"
#else
#define SHARD_FMT "shard_and_%u_%02d_%04d_%ld.npz"
#endif
static void nap_ms(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }
// tmp 를 path 로 바꿔 넣기 (Windows 에서는 기존 파일이 있으면 rename 이 실패하므로)
static bool replace_file(const std::string& tmp, const std::string& path) {
#ifdef _WIN32
    return MoveFileExW(WS(tmp).c_str(), WS(path).c_str(), MOVEFILE_REPLACE_EXISTING) != 0;
#else
    return rename(tmp.c_str(), path.c_str()) == 0;
#endif
}

static std::mutex out_mu;
static std::atomic<bool> g_stop{false};

static void say(const std::string& s) {
    std::lock_guard<std::mutex> lk(out_mu);
    fputs(s.c_str(), stdout);
    fputc('\n', stdout);
    fflush(stdout);
}

// ------------------------------------------------------------------ 칸 이름 / FEN
static std::string sq_name(int i) { return std::string(1, "abcdefghi"[i % 9]) + std::to_string(10 - i / 9); }
static int parse_sq(const std::string& s) {
    if (s.size() < 2 || s[0] < 'a' || s[0] > 'i') return -1;
    int rank = atoi(s.c_str() + 1);
    if (rank < 1 || rank > 10) return -1;
    return (10 - rank) * 9 + (s[0] - 'a');
}
// UCI 수 → 출발*90+도착, 한수쉼(0000 등)은 -2, 실패 -1
static int uci_to_mv(const std::string& u) {
    if (u == "0000" || u == "@@@@" || u == "pass") return -2;
    for (size_t k = 2; k + 1 < u.size(); k++)
        if (isalpha((unsigned char)u[k])) {
            int f = parse_sq(u.substr(0, k)), t = parse_sq(u.substr(k));
            if (f < 0 || t < 0) return -1;
            return f * 90 + t;
        }
    return -1;
}
static std::string cells_fen(const int8_t* c, int side) {
    static const char FC[8] = {0, 'k', 'a', 'b', 'n', 'r', 'c', 'p'};
    std::string s;
    for (int r = 0; r < 10; r++) {
        int e = 0;
        for (int col = 0; col < 9; col++) {
            int p = c[r * 9 + col];
            if (!p) { e++; continue; }
            if (e) { s += char('0' + e); e = 0; }
            char ch = FC[p & 7];
            s += p < 8 ? char(toupper(ch)) : ch;
        }
        if (e) s += char('0' + e);
        if (r < 9) s += '/';
    }
    s += side == 0 ? " w - - 0 1" : " b - - 0 1";
    return s;
}
static const char* ARR[4] = {"HEEH", "EHHE", "HEHE", "EHEH"};   // 마상상마 상마마상 마상마상 상마상마
static void start_cells(int8_t* b, int sc, int sh) {
    memset(b, 0, 90);
    struct { int side, row; const char* arr; int cols[4]; } sets[2] = {{0, 9, ARR[sc], {1, 2, 6, 7}}, {1, 0, ARR[sh], {7, 6, 2, 1}}};
    for (auto& x : sets) {
        int o = x.side * 8;
        b[x.row * 9] = b[x.row * 9 + 8] = o + R;
        b[x.row * 9 + 3] = b[x.row * 9 + 5] = o + A;
        for (int i = 0; i < 4; i++) b[x.row * 9 + x.cols[i]] = o + (x.arr[i] == 'H' ? H : E);
    }
    b[8 * 9 + 4] = K; b[1 * 9 + 4] = 8 + K;
    b[7 * 9 + 1] = b[7 * 9 + 7] = C; b[2 * 9 + 1] = b[2 * 9 + 7] = 8 + C;
    for (int c = 0; c <= 8; c += 2) { b[6 * 9 + c] = P; b[3 * 9 + c] = 8 + P; }
}

// ------------------------------------------------------------------ Fairy-Stockfish 프로세스
struct Engine {
    int pid = -1;          // 실행 중이면 0 이상
    FILE* in = nullptr;    // 엔진 → 나
    FILE* out = nullptr;   // 나 → 엔진
    std::string err;
#ifdef _WIN32
    HANDLE hproc = nullptr;
    bool start(const std::string& exe) {
        SECURITY_ATTRIBUTES sa{sizeof(sa), nullptr, TRUE};
        HANDLE outR, outW, inR, inW;
        if (!CreatePipe(&outR, &outW, &sa, 0)) return false;
        if (!CreatePipe(&inR, &inW, &sa, 0)) { CloseHandle(outR); CloseHandle(outW); return false; }
        SetHandleInformation(outR, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(inW, HANDLE_FLAG_INHERIT, 0);
        HANDLE nul = CreateFileW(L"NUL", GENERIC_WRITE, FILE_SHARE_WRITE, &sa, OPEN_EXISTING, 0, nullptr);
        STARTUPINFOW si{};
        si.cb = sizeof(si);
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdInput = inR; si.hStdOutput = outW; si.hStdError = nul;
        PROCESS_INFORMATION pi{};
        std::wstring cmd = L"\"" + WS(exe) + L"\"";
        std::string dir = exe.substr(0, exe.find_last_of("\\/") == std::string::npos ? 0 : exe.find_last_of("\\/"));
        std::wstring wdir = WS(dir);
        BOOL ok = CreateProcessW(nullptr, &cmd[0], nullptr, nullptr, TRUE, CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS,
                                 nullptr, wdir.empty() ? nullptr : wdir.c_str(), &si, &pi);
        CloseHandle(outW); CloseHandle(inR);
        if (nul != INVALID_HANDLE_VALUE) CloseHandle(nul);
        if (!ok) { err = "실행 실패 (Windows 오류 " + std::to_string(GetLastError()) + ")"; CloseHandle(outR); CloseHandle(inW); return false; }
        CloseHandle(pi.hThread);
        hproc = pi.hProcess;
        pid = 1;
        in = _fdopen(_open_osfhandle((intptr_t)outR, _O_RDONLY), "r");
        out = _fdopen(_open_osfhandle((intptr_t)inW, 0), "w");
        return in && out;
    }
    void stop() {
        if (pid >= 0 && hproc) {
            if (out) { fputs("quit\n", out); fflush(out); }
            if (WaitForSingleObject(hproc, 1500) != WAIT_OBJECT_0) TerminateProcess(hproc, 1);
            CloseHandle(hproc);
            hproc = nullptr;
        }
        pid = -1;
        if (in) fclose(in);
        if (out) fclose(out);
        in = out = nullptr;
    }
#else

    bool start(const std::string& exe) {
        int a[2], b[2];
        if (pipe(a) || pipe(b)) return false;
        pid = fork();
        if (pid < 0) return false;
        if (pid == 0) {
            dup2(b[0], 0); dup2(a[1], 1);
            int dn = open("/dev/null", O_WRONLY);
            if (dn >= 0) dup2(dn, 2);
            close(a[0]); close(a[1]); close(b[0]); close(b[1]);
            execl(exe.c_str(), exe.c_str(), (char*)nullptr);
            _exit(127);
        }
        close(a[1]); close(b[0]);
        in = fdopen(a[0], "r");
        out = fdopen(b[1], "w");
        return in && out;
    }
    void stop() {
        if (pid > 0) {
            if (out) { fputs("quit\n", out); fflush(out); }
            for (int i = 0; i < 30; i++) {
                if (waitpid(pid, nullptr, WNOHANG) == pid) { pid = -1; break; }
                nap_ms(50);
            }
            if (pid > 0) { kill(pid, SIGKILL); waitpid(pid, nullptr, 0); }
            pid = -1;
        }
        if (in) fclose(in);
        if (out) fclose(out);
        in = out = nullptr;
    }
#endif
    void send(const std::string& s) { fputs(s.c_str(), out); fputc('\n', out); fflush(out); }
    bool line(std::string& s) {
        char buf[8192];
        if (!fgets(buf, sizeof buf, in)) return false;
        s = buf;
        while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back();
        return true;
    }
    bool until(const char* prefix, std::vector<std::string>* keep = nullptr) {
        std::string s;
        size_t n = strlen(prefix);
        while (line(s)) {
            if (keep) keep->push_back(s);
            if (s.compare(0, n, prefix) == 0) return true;
        }
        return false;
    }
};

struct Info { int cp = 0; bool has = false; std::string pv0; };

static int score_of(const Info& i) { return std::max(-3000, std::min(3000, i.cp)); }

static Info parse_info(const std::string& l, int& mpv) {
    Info r;
    mpv = 1;
    const char* p = l.c_str();
    std::vector<std::string> t;
    std::string cur;
    for (; *p; p++) {
        if (*p == ' ') { if (!cur.empty()) t.push_back(cur), cur.clear(); }
        else cur += *p;
    }
    if (!cur.empty()) t.push_back(cur);
    for (size_t i = 0; i < t.size(); i++) {
        if (t[i] == "lowerbound" || t[i] == "upperbound") { r.has = false; return r; }
        if (t[i] == "multipv" && i + 1 < t.size()) mpv = atoi(t[i + 1].c_str());
        else if (t[i] == "score" && i + 2 < t.size()) {
            if (t[i + 1] == "cp") r.cp = atoi(t[i + 2].c_str());
            else if (t[i + 1] == "mate") r.cp = atoi(t[i + 2].c_str()) > 0 ? 3000 : -3000;
        } else if (t[i] == "pv" && i + 1 < t.size()) { r.pv0 = t[i + 1]; r.has = true; break; }
    }
    return r;
}

// ------------------------------------------------------------------ .npz (zip, deflate)
static void put16(std::string& s, uint16_t v) { s += char(v & 255); s += char(v >> 8); }
static void put32(std::string& s, uint32_t v) { for (int i = 0; i < 4; i++) s += char((v >> (8 * i)) & 255); }

static std::string npy(const void* data, size_t bytes, const char* descr, int n, int cols) {
    std::string hdr = std::string("{'descr': '") + descr + "', 'fortran_order': False, 'shape': (" + std::to_string(n) +
                      (cols ? ", " + std::to_string(cols) + ")" : ",)") + ", }";
    size_t total = 10 + hdr.size() + 1;
    hdr += std::string((64 - total % 64) % 64, ' ') + "\n";
    std::string o = "\x93NUMPY";
    o += char(1); o += char(0);
    put16(o, (uint16_t)hdr.size());
    o += hdr;
    o.append((const char*)data, bytes);
    return o;
}

static bool write_npz(const std::string& path, const std::vector<std::pair<std::string, std::string>>& files) {
    std::string zipb, central;
    for (auto& f : files) {
        const std::string& raw = f.second;
        uLong crc = crc32(0L, (const Bytef*)raw.data(), (uInt)raw.size());
        z_stream zs{};
        if (deflateInit2(&zs, 6, Z_DEFLATED, -15, 8, Z_DEFAULT_STRATEGY) != Z_OK) return false;
        std::string comp(deflateBound(&zs, raw.size()) + 16, '\0');
        zs.next_in = (Bytef*)raw.data(); zs.avail_in = (uInt)raw.size();
        zs.next_out = (Bytef*)&comp[0]; zs.avail_out = (uInt)comp.size();
        deflate(&zs, Z_FINISH);
        comp.resize(zs.total_out);
        deflateEnd(&zs);
        uint32_t off = (uint32_t)zipb.size();
        std::string lh;
        put32(lh, 0x04034b50); put16(lh, 20); put16(lh, 0); put16(lh, 8); put16(lh, 0); put16(lh, 0x21);
        put32(lh, (uint32_t)crc); put32(lh, (uint32_t)comp.size()); put32(lh, (uint32_t)raw.size());
        put16(lh, (uint16_t)f.first.size()); put16(lh, 0);
        zipb += lh + f.first + comp;
        std::string ch;
        put32(ch, 0x02014b50); put16(ch, 20); put16(ch, 20); put16(ch, 0); put16(ch, 8); put16(ch, 0); put16(ch, 0x21);
        put32(ch, (uint32_t)crc); put32(ch, (uint32_t)comp.size()); put32(ch, (uint32_t)raw.size());
        put16(ch, (uint16_t)f.first.size()); put16(ch, 0); put16(ch, 0); put16(ch, 0); put16(ch, 0);
        put32(ch, 0); put32(ch, off);
        central += ch + f.first;
    }
    std::string end;
    put32(end, 0x06054b50); put16(end, 0); put16(end, 0); put16(end, (uint16_t)files.size()); put16(end, (uint16_t)files.size());
    put32(end, (uint32_t)central.size()); put32(end, (uint32_t)zipb.size()); put16(end, 0);
    std::string tmp = path + ".part";
    FILE* fp = fopen_u8(tmp, "wb");
    if (!fp) return false;
    bool ok = fwrite(zipb.data(), 1, zipb.size(), fp) == zipb.size() &&
              fwrite(central.data(), 1, central.size(), fp) == central.size() &&
              fwrite(end.data(), 1, end.size(), fp) == end.size();
    ok = (fclose(fp) == 0) && ok;
    if (!ok || !replace_file(tmp, path)) { remove_u8(tmp); return false; }
    return true;
}

// ------------------------------------------------------------------ 초반 국면 캐시
// 초반 몇 수는 판마다 같은 국면이 자주 나오므로, 한 번 탐색한 결과를 재사용하고 다시 기록하지 않는다.
// 파일로 저장해 두어 다음 실행에도 이어서 쓴다.
struct CacheEntry { std::string best; int score; int mpv; std::vector<std::pair<std::string, int>> cands; };
static const int CACHE_PLIES = 24;
static const size_t CACHE_MAX = 3000000;
static std::mutex cache_mu;
static std::unordered_map<std::string, CacheEntry> g_cache;
static std::atomic<long> cache_hits{0};

static void cache_load(const std::string& path, int nodes) {
    FILE* f = fopen_u8(path, "rb");
    if (!f) return;
    char magic[8] = {0};
    int fileNodes = 0;
    if (fread(magic, 1, 8, f) != 8 || memcmp(magic, "JGCACHE1", 8) || fread(&fileNodes, 4, 1, f) != 1 || fileNodes != nodes) {
        fclose(f);   // 노드 수가 다르면 품질이 달라지므로 쓰지 않음
        return;
    }
    char key[91];
    while (fread(key, 1, 91, f) == 91) {
        CacheEntry e;
        uint8_t mpv, n, len;
        int16_t sc;
        if (fread(&mpv, 1, 1, f) != 1 || fread(&sc, 2, 1, f) != 1 || fread(&n, 1, 1, f) != 1) break;
        e.mpv = mpv; e.score = sc;
        bool ok = true;
        for (int i = 0; i < n && ok; i++) {
            char tok[32];
            int16_t s2;
            if (fread(&len, 1, 1, f) != 1 || len >= 32 || fread(tok, 1, len, f) != len || fread(&s2, 2, 1, f) != 1) { ok = false; break; }
            e.cands.push_back({std::string(tok, len), s2});
        }
        if (!ok || e.cands.empty()) break;
        e.best = e.cands[0].first;
        g_cache[std::string(key, 91)] = e;
    }
    fclose(f);
}

static void cache_save(const std::string& path, int nodes) {
    std::string tmp = path + ".part";
    FILE* f = fopen_u8(tmp, "wb");
    if (!f) return;
    std::lock_guard<std::mutex> lk(cache_mu);
    fwrite("JGCACHE1", 1, 8, f);
    fwrite(&nodes, 4, 1, f);
    for (auto& kv : g_cache) {
        const CacheEntry& e = kv.second;
        if (e.cands.empty() || e.cands[0].first != e.best) continue;
        fwrite(kv.first.data(), 1, 91, f);
        uint8_t mpv = (uint8_t)e.mpv, n = (uint8_t)std::min<size_t>(e.cands.size(), 8);
        int16_t sc = (int16_t)e.score;
        fwrite(&mpv, 1, 1, f); fwrite(&sc, 2, 1, f); fwrite(&n, 1, 1, f);
        for (int i = 0; i < n; i++) {
            uint8_t len = (uint8_t)e.cands[i].first.size();
            int16_t s2 = (int16_t)e.cands[i].second;
            fwrite(&len, 1, 1, f); fwrite(e.cands[i].first.data(), 1, len, f); fwrite(&s2, 2, 1, f);
        }
    }
    if (fclose(f) == 0) replace_file(tmp, path);
    else remove_u8(tmp);
}

// ------------------------------------------------------------------ 자가대국
struct Rec { int8_t cells[90]; int8_t side; int16_t move; int16_t score; };

struct Cfg {
    std::string fs, nnue, outdir;
    int workers = 4, nodes = 20000, flush = 10, hash = 16, max_plies = 300, save_sec = 300;
    uint32_t seed = 1;
};

struct Worker {
    int id;
    const Cfg* cfg;
    Engine eng;
    std::mt19937 rng;
    std::vector<Rec> buf;
    std::vector<int8_t> res;     // 둘 차례 기준 결과
    int shard = 0;
    bool nnue_reported = false;
    time_t last_flush = time(nullptr);
    long long rep_nodes = 0, rep_us = 0;
    int rep_cnt = 0;

    // 엔진은 자기 폴더에서 실행되므로, 같은 폴더의 NNUE 는 파일 이름만 넘김 (한글 경로 문제 방지)
    std::string nnue_for_engine() const {
        const std::string& e = cfg->fs; const std::string& n = cfg->nnue;
        size_t a = e.find_last_of("\\/"), b = n.find_last_of("\\/");
        if (a != std::string::npos && b != std::string::npos && e.substr(0, a) == n.substr(0, b)) return n.substr(b + 1);
#ifdef _WIN32
        std::wstring w = WS(n);
        int k = WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, nullptr, 0, nullptr, nullptr);
        std::string acp(k > 0 ? k - 1 : 0, '\0');
        if (k > 1) WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, &acp[0], k, nullptr, nullptr);
        return acp;
#else
        return n;
#endif
    }

    bool handshake() {
        eng.err.clear();
        if (!eng.start(cfg->fs)) return false;
        eng.send("uci");
        std::vector<std::string> lines;
        if (!eng.until("uciok", &lines)) { eng.err = "(엔진이 응답하지 않음)"; return false; }
        std::string variant = "janggi";
        for (auto& l : lines)
            if (l.find("option name UCI_Variant") == 0 && l.find(" janggimodern") != std::string::npos) variant = "janggimodern";
        eng.send("setoption name UCI_Variant value " + variant);
        eng.send("setoption name Threads value 1");
        eng.send("setoption name Hash value " + std::to_string(cfg->hash));
        if (!cfg->nnue.empty()) eng.send("setoption name EvalFile value " + nnue_for_engine());
        eng.send("isready");
        if (!eng.until("readyok")) { eng.err = "(NNUE 파일을 읽지 못했을 수 있음)"; return false; }
        eng.send("position fen rnba1abnr/4k4/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/4K4/RNBA1ABNR w - - 0 1");
        eng.send("go depth 1");
        std::vector<std::string> out;
        if (!eng.until("bestmove", &out)) return false;
        if (id == 0 && !nnue_reported) {      // 신경망을 실제로 쓰는지 알림
            nnue_reported = true;
            std::string st = "U unknown";
            for (auto& l : out) {
                size_t p = l.find("NNUE evaluation using ");
                if (p != std::string::npos) { st = "U nnue " + l.substr(p + 22, l.find(" enabled") == std::string::npos ? std::string::npos : l.find(" enabled") - p - 22); break; }
                if (l.find("classical evaluation enabled") != std::string::npos) { st = "U classical"; break; }
            }
            say(st);
        }
        return true;
    }

    void flush_file() {
        if (buf.empty()) return;
        int n = (int)buf.size();
        std::vector<int8_t> boards(n * 90), side(n), result(n);
        std::vector<int16_t> mv(n), sc(n);
        for (int i = 0; i < n; i++) {
            memcpy(&boards[i * 90], buf[i].cells, 90);
            side[i] = buf[i].side; mv[i] = buf[i].move; sc[i] = buf[i].score; result[i] = res[i];
        }
        char name[160];
        snprintf(name, sizeof name, SHARD_FMT, cfg->seed, id, shard, (long)time(nullptr));
        std::string path = cfg->outdir + "/" + name;
        bool ok = write_npz(path, {{"boards.npy", npy(boards.data(), boards.size(), "|i1", n, 90)},
                                   {"side.npy", npy(side.data(), side.size(), "|i1", n, 0)},
                                   {"move.npy", npy(mv.data(), mv.size() * 2, "<i2", n, 0)},
                                   {"score.npy", npy(sc.data(), sc.size() * 2, "<i2", n, 0)},
                                   {"result.npy", npy(result.data(), result.size(), "|i1", n, 0)}});
        if (ok) say("F " + path + " " + std::to_string(n));
        else say("E 파일 저장 실패: " + path);
        buf.clear(); res.clear();
        shard++;
    }

    // 한 판 → 성공하면 true (엔진이 죽으면 false)
    bool play_one() {
        int8_t cells[90];
        start_cells(cells, rng() % 4, rng() % 4);
        std::string fen = cells_fen(cells, 0);
        Board bd;
        bd.set(cells, 0, 0);
        std::string moves;               // "position ... moves" 뒤에 붙일 문자열
        std::vector<int> hist;
        std::vector<char> caps;
        std::vector<Rec> recs;
        int rand_plies = rng() % 13;
        int result_cho = 0;
        const char* reason = "수제한";
        eng.send("ucinewgame");
        eng.send("isready");
        if (!eng.until("readyok")) return false;
        uint16_t lg[256];
        int cur_mpv = -1;
        for (int ply = 0; ply < cfg->max_plies; ply++) {
            int nl = bd.legal(lg);
            int oc = bd.outcome(lg, nl);
            bool chk = bd.in_check();
            if (oc == 2 && (int)hist.size() >= 200 && !(caps.size() && caps.back()) && !chk) { reason = "200수"; break; }
            if (oc != 2) {
                result_cho = bd.side == 0 ? oc : -oc;
                reason = bd.passes < 2 ? "외통" : "점수";
                break;
            }
            int mpv = ply < rand_plies ? 4 : 1;
            std::string best;
            int score = 0;
            std::vector<std::pair<std::string, int>> cands;   // (수, 점수) — MultiPV 후보
            bool cached = false;
            std::string key;
            if (ply < CACHE_PLIES) {
                key.resize(91);
                bd.cells((int8_t*)&key[0]);
                key[90] = (char)bd.side;
                std::lock_guard<std::mutex> lk(cache_mu);
                auto it = g_cache.find(key);
                if (it != g_cache.end() && (mpv == 1 || it->second.mpv > 1)) {
                    best = it->second.best; score = it->second.score; cands = it->second.cands;
                    cached = true;
                    cache_hits++;
                }
            }
            if (!cached) {
                if (mpv != cur_mpv) { eng.send("setoption name MultiPV value " + std::to_string(mpv)); cur_mpv = mpv; }
                eng.send("position fen " + fen + (moves.empty() ? "" : " moves" + moves));
                auto t_go = std::chrono::steady_clock::now();
                eng.send("go nodes " + std::to_string(cfg->nodes));
                std::map<int, Info> infos;
                std::string l;
                bool got = false;
                long long last_nodes = 0;
                while (eng.line(l)) {
                    if (l.compare(0, 5, "info ") == 0) {
                        size_t q = l.find(" nodes ");
                        if (q != std::string::npos) last_nodes = atoll(l.c_str() + q + 7);
                    }
                    if (l.compare(0, 5, "info ") == 0 && l.find(" pv ") != std::string::npos) {
                        int k;
                        Info in = parse_info(l, k);
                        if (in.has) infos[k] = in;
                    } else if (l.compare(0, 9, "bestmove ") == 0) {
                        size_t e = l.find(' ', 9);
                        best = l.substr(9, e == std::string::npos ? std::string::npos : e - 9);
                        got = true;
                        break;
                    }
                }
                if (!got) return false;
                rep_nodes += last_nodes;
                rep_us += std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - t_go).count();
                if (++rep_cnt >= 10) {   // 10수마다 속도 보고
                    say("N " + std::to_string(id) + " " + std::to_string(rep_nodes) + " " + std::to_string(rep_us));
                    rep_nodes = rep_us = 0; rep_cnt = 0;
                }
                score = infos.count(1) ? score_of(infos[1]) : 0;
                for (auto& kv : infos)
                    if (!kv.second.pv0.empty()) cands.push_back({kv.second.pv0, score_of(kv.second)});
                if (ply < CACHE_PLIES && best != "(none)" && best != "none") {
                    std::lock_guard<std::mutex> lk(cache_mu);
                    if (g_cache.size() < CACHE_MAX) g_cache[key] = CacheEntry{best, score, mpv, cands};
                }
            }
            if (best == "(none)" || best == "none") { result_cho = bd.side == 0 ? -1 : 1; reason = "외통"; break; }
            std::string choose = best;
            if (mpv > 1 && cands.size() > 1) {
                std::vector<std::string> ok;
                for (auto& c : cands)
                    if (c.second >= score - 120) ok.push_back(c.first);
                if (!ok.empty()) choose = ok[rng() % ok.size()];
            }
            auto to_mv = [&](const std::string& u) {
                int m = uci_to_mv(u);
                if (m == -2) { int k = IDX[bd.king[bd.side]]; m = k * 90 + k; }
                return m;
            };
            int bm = to_mv(best), cm = to_mv(choose);
            if (bm < 0 || cm < 0) { reason = "불일치"; break; }
            if (!cached) {          // 이미 탐색한 초반 국면은 다시 기록하지 않음 (중복 데이터)
                Rec r;
                bd.cells(r.cells);
                r.side = (int8_t)bd.side; r.move = (int16_t)bm; r.score = (int16_t)score;
                recs.push_back(r);
            }
            bool legal_ok = false;
            for (int i = 0; i < nl; i++) if (lg[i] == cm) { legal_ok = true; break; }
            if (!legal_ok) { reason = "불일치"; break; }
            int f = cm / 90, t = cm % 90;
            caps.push_back(f != t && bd.b[BSQ[t]] != 0);
            bd.play(cm);
            hist.push_back(cm);
            moves += " " + choose;
        }
        if (result_cho == 0) {
            double sc[2] = {0.0, 1.5};
            for (int i = 0; i < 90; i++) { int p = bd.b[BSQ[i]]; if (p) sc[p >> 3] += VAL[p & 7]; }
            result_cho = sc[0] > sc[1] ? 1 : -1;
        }
        if (recs.empty()) return true;
        for (auto& r : recs) {
            buf.push_back(r);
            res.push_back((int8_t)(r.side == 0 ? result_cho : -result_cho));
        }
        say("G " + std::to_string(recs.size()) + " " + std::to_string(result_cho) + " " + std::to_string(hist.size()) + " " + reason);
        return true;
    }

    void run() {
        rng.seed(cfg->seed * 1000u + (uint32_t)id);
        int fails = 0, games = 0;
        while (!g_stop) {
            if (eng.pid < 0) {
                if (!handshake()) {
                    eng.stop();
                    say("E 워커 " + std::to_string(id) + ": 엔진을 시작하지 못했습니다 " + eng.err);
                    if (++fails >= 3) break;
                    nap_ms(1000);
                    continue;
                }
                say("R " + std::to_string(id));
            }
            if (!play_one()) {
                eng.stop();
                say("E 워커 " + std::to_string(id) + ": 엔진이 멈춰 다시 시작합니다");
                if (++fails >= 5) break;
                continue;
            }
            fails = 0;
            ++games;
            if (games % cfg->flush == 0 || time(nullptr) - last_flush >= cfg->save_sec) { flush_file(); last_flush = time(nullptr); }
        }
        flush_file();
        eng.stop();
    }
};

int main(int argc_, char** argv_) {
#ifdef _WIN32
    int argc = 0;
    LPWSTR* wargv = CommandLineToArgvW(GetCommandLineW(), &argc);
    std::vector<std::string> args8(argc);
    std::vector<char*> argvv(argc + 1, nullptr);
    for (int i = 0; i < argc; i++) { args8[i] = U8(wargv[i]); argvv[i] = &args8[i][0]; }
    char** argv = argvv.data();
    (void)argc_; (void)argv_;
#else
    int argc = argc_;
    char** argv = argv_;
#endif
    if (argc < 6) {
        fprintf(stderr, "사용: gen <fairy-stockfish> <nnue> <출력폴더> <워커> <노드> [시드] [저장 간격] [해시MB] [캐시 파일] [저장 간격(초)]\n");
        return 2;
    }
#ifndef _WIN32
    signal(SIGPIPE, SIG_IGN);
#else
    SetConsoleCtrlHandler(nullptr, TRUE);   // Ctrl+C 는 부모(Python)가 받아서 'q' 로 알려 줌 → 두던 판까지 저장
#endif
    init_tables();
    Cfg cfg;
    cfg.fs = argv[1]; cfg.nnue = argv[2]; cfg.outdir = argv[3];
    cfg.workers = std::max(1, atoi(argv[4]));
    cfg.nodes = std::max(100, atoi(argv[5]));
    cfg.seed = argc > 6 ? (uint32_t)strtoul(argv[6], nullptr, 10) : (uint32_t)time(nullptr) % 100000;
    if (argc > 7) cfg.flush = std::max(1, atoi(argv[7]));
    if (argc > 8) cfg.hash = std::max(1, atoi(argv[8]));
    std::string cache_path = argc > 9 ? argv[9] : "";
    if (argc > 10) cfg.save_sec = std::max(10, atoi(argv[10]));
    if (!cache_path.empty()) {
        cache_load(cache_path, cfg.nodes);
        say("C " + std::to_string(g_cache.size()));
    }
    std::atomic<bool> done{false};
    std::thread saver([&] {     // 5분마다 캐시 저장 (앱이 강제로 꺼져도 대부분 남도록)
        int t = 0;
        while (!done) {
            nap_ms(1000);
            if (++t % 300 == 0 && !cache_path.empty()) cache_save(cache_path, cfg.nodes);
        }
    });
    std::thread watcher([] {
        int c;
        while ((c = getchar()) != EOF)
            if (c == 'q') break;
        g_stop = true;
    });
    watcher.detach();
    std::vector<Worker> ws(cfg.workers);
    std::vector<std::thread> th;
    for (int i = 0; i < cfg.workers; i++) {
        ws[i].id = i;
        ws[i].cfg = &cfg;
        th.emplace_back([&ws, i] { ws[i].run(); });
    }
    for (auto& t : th) t.join();
    done = true;
    saver.join();
    if (!cache_path.empty()) cache_save(cache_path, cfg.nodes);
    say("H " + std::to_string(cache_hits.load()) + " " + std::to_string(g_cache.size()));
    say("D");
    return 0;
}
