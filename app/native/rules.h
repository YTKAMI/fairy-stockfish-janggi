#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <random>
#include <vector>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

using namespace std;

// ------------------------------------------------------------------ 규칙
constexpr int W = 15, OFF = 64;
enum { K = 1, A, E, H, R, C, P };
static const int ORTH[4] = {-W, W, -1, 1};
static const int PERP[4][2] = {{-1, 1}, {-1, 1}, {-W, W}, {-W, W}};
static const int VAL[8] = {0, 0, 3, 3, 5, 13, 7, 2};
int BSQ[90], IDX[240];
uint8_t PAL[240], DPT[240];
int DIAGN[240], DIAGD[240][4];

void init_tables() {
    for (int i = 0; i < 240; i++) IDX[i] = -1;
    for (int r = 0; r < 10; r++)
        for (int c = 0; c < 9; c++) {
            int s = (r + 3) * W + c + 3;
            BSQ[r * 9 + c] = s;
            IDX[s] = r * 9 + c;
            if (c >= 3 && c <= 5 && (r <= 2 || r >= 7)) {
                PAL[s] = r >= 7 ? 1 : 2;
                DPT[s] = (r == 1 || r == 8) ? (c == 4) : (c != 4);
            }
        }
    const int dd[4] = {-W - 1, -W + 1, W - 1, W + 1};
    for (int s = 0; s < 240; s++) {
        DIAGN[s] = 0;
        if (!DPT[s]) continue;
        for (int d : dd)
            if (DPT[s + d]) DIAGD[s][DIAGN[s]++] = d;
    }
}

struct Board {
    int b[240];
    int side, passes;
    int king[2];
    struct U { int f, t, cap, prev; } st[1024];
    int sp = 0;

    void set(const int8_t* cells, int s, int ps) {
        for (int i = 0; i < 240; i++) b[i] = OFF;
        for (int i = 0; i < 90; i++) {
            int p = cells[i];
            b[BSQ[i]] = p;
            if (p && (p & 7) == K) king[p >> 3] = BSQ[i];
        }
        side = s; passes = ps; sp = 0;
    }
    void cells(int8_t* out) const { for (int i = 0; i < 90; i++) out[i] = (int8_t)b[BSQ[i]]; }

    void push(int f, int t) {
        int cap = 0, prev = passes;
        if (f != t) {
            int p = b[f];
            cap = b[t];
            b[t] = p; b[f] = 0;
            if ((p & 7) == K) king[side] = t;
            passes = 0;
        } else passes++;
        st[sp++] = {f, t, cap, prev};
        side ^= 1;
    }
    void pop() {
        U u = st[--sp];
        side ^= 1;
        if (u.f != u.t) {
            int p = b[u.t];
            b[u.f] = p; b[u.t] = u.cap;
            if ((p & 7) == K) king[side] = u.f;
        }
        passes = u.prev;
    }

    bool attacked(int s, int by) const {
        const int Rb = by * 8 + R, Cb = by * 8 + C, Hb = by * 8 + H, Eb = by * 8 + E, Pb = by * 8 + P;
        for (int k = 0; k < 4; k++) {
            int d = ORTH[k], x = s + d;
            while (b[x] == 0) x += d;
            int q = b[x];
            if (q == Rb) return true;
            if (q != OFF && (q & 7) != C) {
                x += d;
                while (b[x] == 0) x += d;
                if (b[x] == Cb) return true;
            }
        }
        if (DPT[s])
            for (int k = 0; k < DIAGN[s]; k++) {
                int d = DIAGD[s][k], x = s + d;
                while (DPT[x] && b[x] == 0) x += d;
                if (!DPT[x]) continue;
                int q = b[x];
                if (q == Rb) return true;
                if ((q & 7) != C) {
                    x += d;
                    while (DPT[x] && b[x] == 0) x += d;
                    if (DPT[x] && b[x] == Cb) return true;
                }
            }
        for (int k = 0; k < 4; k++) {
            int d = ORTH[k];
            for (int j = 0; j < 2; j++) {
                int pp = PERP[k][j];
                int h = s - 2 * d - pp;
                if (h >= 0 && h < 240 && b[h] == Hb && b[h + d] == 0) return true;
                int e = s - 3 * d - 2 * pp;
                if (e >= 0 && e < 240 && b[e] == Eb && b[e + d] == 0 && b[e + 2 * d + pp] == 0) return true;
            }
        }
        int fb = by ? W : -W;
        if (b[s - fb] == Pb || b[s - 1] == Pb || b[s + 1] == Pb) return true;
        if (DPT[s])
            for (int k = -1; k <= 1; k += 2) {
                int a = s - fb - k;
                if (DPT[a] && b[a] == Pb) return true;
            }
        return false;
    }
    bool in_check() const { return attacked(king[side], side ^ 1); }

    int pseudo(int* out) const {
        int n = 0, sd = side, own = sd + 1;
        auto ok = [&](int x) { int q = b[x]; return q != OFF && (!q || (q >> 3) != sd); };
        for (int i = 0; i < 90; i++) {
            int s = BSQ[i], p = b[s];
            if (!p || (p >> 3) != sd) continue;
            switch (p & 7) {
            case K: case A:
                for (int k = 0; k < 4; k++) { int x = s + ORTH[k]; if (PAL[x] == own && ok(x)) out[n++] = s | x << 8; }
                for (int k = 0; k < DIAGN[s]; k++) { int x = s + DIAGD[s][k]; if (PAL[x] == own && ok(x)) out[n++] = s | x << 8; }
                break;
            case R:
                for (int k = 0; k < 4; k++) {
                    int d = ORTH[k], x = s + d;
                    while (b[x] == 0) { out[n++] = s | x << 8; x += d; }
                    if (ok(x)) out[n++] = s | x << 8;
                }
                for (int k = 0; k < DIAGN[s]; k++) {
                    int d = DIAGD[s][k], x = s + d;
                    while (DPT[x] && b[x] == 0) { out[n++] = s | x << 8; x += d; }
                    if (DPT[x] && (b[x] >> 3) != sd) out[n++] = s | x << 8;
                }
                break;
            case C:
                for (int k = 0; k < 4; k++) {
                    int d = ORTH[k], x = s + d;
                    while (b[x] == 0) x += d;
                    int q = b[x];
                    if (q == OFF || (q & 7) == C) continue;
                    x += d;
                    while (b[x] == 0) { out[n++] = s | x << 8; x += d; }
                    q = b[x];
                    if (q != OFF && (q >> 3) != sd && (q & 7) != C) out[n++] = s | x << 8;
                }
                for (int k = 0; k < DIAGN[s]; k++) {
                    int d = DIAGD[s][k], x = s + d;
                    while (DPT[x] && b[x] == 0) x += d;
                    if (!DPT[x] || (b[x] & 7) == C) continue;
                    x += d;
                    while (DPT[x] && b[x] == 0) { out[n++] = s | x << 8; x += d; }
                    if (DPT[x]) { int q = b[x]; if ((q >> 3) != sd && (q & 7) != C) out[n++] = s | x << 8; }
                }
                break;
            case H:
                for (int k = 0; k < 4; k++) {
                    int d = ORTH[k];
                    if (b[s + d]) continue;
                    for (int j = 0; j < 2; j++) { int x = s + 2 * d + PERP[k][j]; if (ok(x)) out[n++] = s | x << 8; }
                }
                break;
            case E:
                for (int k = 0; k < 4; k++) {
                    int d = ORTH[k];
                    if (b[s + d]) continue;
                    for (int j = 0; j < 2; j++) {
                        int pp = PERP[k][j];
                        if (b[s + 2 * d + pp]) continue;
                        int x = s + 3 * d + 2 * pp;
                        if (x >= 0 && x < 240 && ok(x)) out[n++] = s | x << 8;
                    }
                }
                break;
            case P: {
                int fw = sd ? W : -W;
                int xs[3] = {s + fw, s - 1, s + 1};
                for (int x : xs) if (ok(x)) out[n++] = s | x << 8;
                if (DPT[s])
                    for (int k = -1; k <= 1; k += 2) {
                        int x = s + fw + k;
                        if (DPT[x]) { int q = b[x]; if (!q || (q >> 3) != sd) out[n++] = s | x << 8; }
                    }
                break;
            }
            }
        }
        return n;
    }

    // 합법수 (출발칸*90+도착칸), 한수쉼 포함
    int legal(uint16_t* out) {
        int buf[256];
        int n = pseudo(buf), m = 0, me = side;
        for (int i = 0; i < n; i++) {
            int f = buf[i] & 255, t = buf[i] >> 8;
            push(f, t);
            if (!attacked(king[me], me ^ 1)) out[m++] = (uint16_t)(IDX[f] * 90 + IDX[t]);
            pop();
        }
        if (!in_check()) { int k = IDX[king[me]]; out[m++] = (uint16_t)(k * 90 + k); }
        return m;
    }
    void play(int mv) { push(BSQ[mv / 90], BSQ[mv % 90]); }

    // 둘 차례 기준: 2 = 진행 중, -1 패, +1 승
    int outcome(const uint16_t* lg, int n) {
        bool real = false;
        for (int i = 0; i < n; i++) if (lg[i] / 90 != lg[i] % 90) { real = true; break; }
        if (!real && in_check()) return -1;
        if (n == 0) return -1;
        if (passes >= 2) {
            double sc[2] = {0.0, 1.5};
            for (int i = 0; i < 90; i++) { int p = b[BSQ[i]]; if (p) sc[p >> 3] += VAL[p & 7]; }
            return sc[side] > sc[side ^ 1] ? 1 : -1;
        }
        return 2;
    }
};

inline int orient(int i, int side) { return side ? 89 - i : i; }
inline uint16_t pidx(uint16_t mv, int side) { return (uint16_t)(orient(mv / 90, side) * 90 + orient(mv % 90, side)); }
