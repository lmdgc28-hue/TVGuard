package com.kmdgc.c2guard;

import android.content.Context;
import android.widget.Button;
import android.widget.TextView;

/**
 * 支持中英文分层字号与颜色动态生效的原生 TextView / Button：
 * 重写 setText 确保面板内异步刷新状态文本后依然保持中英文自定义样式。
 */
final class FontWidgets {
    private FontWidgets() {}

    static final class Label extends TextView {
        int level = 2;
        float canvasSize = UiTokens.FS_BODY;
        int weight = 0;

        Label(Context c, int level, float canvasSize, int baseColor, int weight) {
            super(c);
            this.level = level; this.canvasSize = canvasSize; this.weight = weight;
            UiTokens.applyText(c, this, canvasSize, baseColor, weight);
        }

        @Override public void setText(CharSequence text, BufferType type) {
            boolean light = FontStyle.isLight(getContext());
            super.setText(FontStyle.spannableFor(getContext(), text, level, canvasSize, weight, light), type);
        }
    }

    static final class Btn extends Button {
        int level = 2;
        float canvasSize = UiTokens.FS_BODY;
        int weight = 1;

        Btn(Context c, int level, float canvasSize, int color, int weight) {
            super(c);
            this.level = level; this.canvasSize = canvasSize; this.weight = weight;
            UiTokens.applyText(c, this, canvasSize, color, weight);
        }

        @Override public void setText(CharSequence text, BufferType type) {
            boolean light = FontStyle.isLight(getContext());
            super.setText(FontStyle.spannableFor(getContext(), text, level, canvasSize, weight, light), type);
        }
    }
}
