package com.minjoon.janggifactory;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 진행률을 장기판 90개 교차점으로 보여 주는 판.
 * 초 진영(아래)부터 한 줄씩 자개 알이 채워지고, 지금 채우는 점은 테두리만 그린다.
 */
public class BoardView extends View {
    static final int COLS = 9, ROWS = 10, POINTS = COLS * ROWS;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path oct = new Path();
    private float progress = 0f;      // 0..1 (지금 바퀴 안에서)
    private boolean running = false;

    public BoardView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.2f * d);
        line.setColor(Palette.LINE);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.6f * d);
        ring.setColor(Palette.PEARL);
        panel.setColor(Palette.DEEP);
        setContentDescription("진행률 판");
    }

    public void set(float p, boolean run) {
        p = Math.max(0f, Math.min(1f, p));
        if (p != progress || run != running) {
            progress = p;
            running = run;
            setContentDescription(String.format("진행률 %.0f퍼센트", p * 100));
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        setMeasuredDimension(w, (int) (w * (ROWS - 1 + 1.4f) / (COLS - 1 + 1.4f)));
    }

    private void octagon(float cx, float cy, float r) {
        oct.reset();
        for (int k = 0; k < 8; k++) {
            double a = Math.PI / 8 + k * Math.PI / 4;
            float x = cx + (float) (r * Math.cos(a)), y = cy + (float) (r * Math.sin(a));
            if (k == 0) oct.moveTo(x, y); else oct.lineTo(x, y);
        }
        oct.close();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float d = getResources().getDisplayMetrics().density;
        c.drawRoundRect(new RectF(0, 0, w, h), 18 * d, 18 * d, panel);
        float step = w / (COLS - 1 + 1.4f);
        float ox = step * 0.7f, oy = (h - step * (ROWS - 1)) / 2f;
        // 판 줄
        for (int r = 0; r < ROWS; r++) c.drawLine(ox, oy + r * step, ox + (COLS - 1) * step, oy + r * step, line);
        for (int col = 0; col < COLS; col++) c.drawLine(ox + col * step, oy, ox + col * step, oy + (ROWS - 1) * step, line);
        // 궁성 대각선 (위: 한, 아래: 초)
        float[][] pal = {{0, 2}, {7, 9}};
        for (float[] p : pal) {
            c.drawLine(ox + 3 * step, oy + p[0] * step, ox + 5 * step, oy + p[1] * step, line);
            c.drawLine(ox + 5 * step, oy + p[0] * step, ox + 3 * step, oy + p[1] * step, line);
        }
        // 자개 알: 아래 줄(초 진영)부터 왼쪽→오른쪽
        float exact = progress * POINTS;
        int full = (int) Math.floor(exact);
        float r = step * 0.34f;
        fill.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xFFF4F7F2, 0xFFBFDCD8, 0xFFE9D3E3, 0xFFF4F7F2}, null, Shader.TileMode.CLAMP));
        for (int i = 0; i < POINTS; i++) {
            int row = ROWS - 1 - i / COLS, col = i % COLS;
            float cx = ox + col * step, cy = oy + row * step;
            if (i < full) {
                octagon(cx, cy, r);
                c.drawPath(oct, fill);
            } else if (i == full && (running || exact > full)) {
                octagon(cx, cy, r);
                ring.setAlpha((int) (90 + 165 * (exact - full)));
                c.drawPath(oct, ring);
                break;
            } else break;
        }
    }
}
