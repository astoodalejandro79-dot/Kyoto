package com.onda.player;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.AudioManager;
import android.widget.SeekBar;
import android.widget.Toast;
import android.content.res.Configuration;
import android.media.audiofx.Equalizer;
import android.media.MediaScannerConnection;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.graphics.Outline;
import android.view.ViewOutlineProvider;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Normalizer;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PICK_COVER = 42;
    private static final int REQ_PICK_FOLDER = 43;
    private static final int REQ_PICK_BG = 44;
    private static final int REQ_PICK_MP4 = 45;
    private static boolean rustReady = false;

    static {
        try {
            System.loadLibrary("onda");
            rustReady = true;
        } catch (Throwable ignored) {}
    }

    private static native int extractEmbeddedCover(String audioPath, String outPath);
    private static native int extractEmbeddedCoverFd(int fd, String outPath);

    static class Track {
        long id;
        Uri uri;
        String filePath;
        String folderKey;
        String folderLabel;
        String title;
        String artist;
        String album;
        long durationMs;
    }

    static class Palette {
        String name;
        int bg, s1, s2, s3, on, muted, primary, onPrimary, container, tertiary;
        Palette(String name, String bg, String s1, String s2, String s3, String on, String muted, String p, String op, String c, String t) {
            this.name = name;
            this.bg = Color.parseColor(bg);
            this.s1 = Color.parseColor(s1);
            this.s2 = Color.parseColor(s2);
            this.s3 = Color.parseColor(s3);
            this.on = Color.parseColor(on);
            this.muted = Color.parseColor(muted);
            this.primary = Color.parseColor(p);
            this.onPrimary = Color.parseColor(op);
            this.container = Color.parseColor(c);
            this.tertiary = Color.parseColor(t);
        }
    }

    static class VinylDiscView extends View {
        private Bitmap labelBitmap;
        private String fallbackLetter = "♪";
        private int accentColor = Color.parseColor("#D3BCFD");
        private int labelBg = Color.parseColor("#4F378A");
        private int holeBg = Color.parseColor("#141218");
        private float angle = 0f;
        private float spinVelocity = 0f;
        private long lastTickMs = 0L;
        private boolean spinning = false;
        private int cachedSize = -1;

        private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint letterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private final Matrix sheenMatrix = new Matrix();
        private Shader sheenShader;

        VinylDiscView(Context ctx) {
            super(ctx);
            groovePaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStyle(Paint.Style.STROKE);
            letterPaint.setTextAlign(Paint.Align.CENTER);
            letterPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        void setColors(int accent, int container, int hole) {
            this.accentColor = accent;
            this.labelBg = container;
            this.holeBg = hole;
            invalidate();
        }

        void setArtwork(Bitmap bmp, String letter) {
            this.labelBitmap = bmp;
            this.fallbackLetter = (letter != null && !letter.isEmpty()) ? letter : "♪";
            invalidate();
        }

        void setSpinning(boolean active) {
            this.spinning = active;
        }

        void step() {
            long now = SystemClock.uptimeMillis();
            if (lastTickMs == 0L) {
                lastTickMs = now;
                return;
            }
            float dt = Math.min(0.05f, Math.max(0.001f, (now - lastTickMs) / 1000f));
            lastTickMs = now;
            float targetDegPerSec = spinning ? 32.0f : 0f;
            float blend = Math.min(1f, dt * 4.5f);
            spinVelocity += (targetDegPerSec - spinVelocity) * blend;
            if (spinVelocity < 0.15f && !spinning) {
                spinVelocity = 0f;
                return;
            }
            angle += spinVelocity * dt;
            if (angle >= 36000f) angle -= 36000f;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            int size = Math.min(w, h);
            if (size <= 4) return;
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float outerR = size * 0.485f;
            float labelR = outerR * 0.46f;
            float spindleR = Math.max(2.2f, outerR * 0.095f);

            if (cachedSize != size) {
                cachedSize = size;
                bodyPaint.setShader(new RadialGradient(
                    cx, cy, outerR,
                    new int[]{
                        Color.parseColor("#1D1D24"),
                        Color.parseColor("#0B0B0F"),
                        Color.parseColor("#14141B"),
                        Color.parseColor("#09090C")
                    },
                    new float[]{0.42f, 0.65f, 0.85f, 1.0f},
                    Shader.TileMode.CLAMP
                ));
                sheenShader = new SweepGradient(
                    cx, cy,
                    new int[]{
                        Color.TRANSPARENT,
                        Color.argb(58, 255, 255, 255),
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                        Color.argb(46, 255, 255, 255),
                        Color.TRANSPARENT
                    },
                    new float[]{0.0f, 0.10f, 0.24f, 0.50f, 0.61f, 0.76f}
                );
                sheenPaint.setShader(sheenShader);
            }

            // Pressed dark LP disc body
            c.drawCircle(cx, cy, outerR, bodyPaint);

            // Fine concentric vinyl micro-grooves
            groovePaint.setStrokeWidth(Math.max(0.6f, size * 0.008f));
            float span = outerR * 0.93f - labelR * 1.09f;
            int rings = 10;
            for (int i = 0; i < rings; i++) {
                float r = labelR * 1.09f + (span * i) / Math.max(1, rings - 1);
                groovePaint.setColor(i % 2 == 0 ? Color.argb(30, 255, 255, 255) : Color.argb(38, 0, 0, 0));
                c.drawCircle(cx, cy, r, groovePaint);
            }

            // Subtle anisotropic specular glint across the vinyl surface
            if (sheenShader != null) {
                sheenMatrix.setRotate(angle * 0.35f - 32f, cx, cy);
                sheenShader.setLocalMatrix(sheenMatrix);
                c.drawCircle(cx, cy, outerR * 0.96f, sheenPaint);
            }

            // Crisp outer glossy edge highlight
            rimPaint.setStrokeWidth(Math.max(0.9f, size * 0.018f));
            rimPaint.setColor(Color.argb(65, 255, 255, 255));
            c.drawCircle(cx, cy, outerR - rimPaint.getStrokeWidth() * 0.5f, rimPaint);

            // Rotating center album label
            c.save();
            c.rotate(angle, cx, cy);

            labelFill.setStyle(Paint.Style.FILL);
            labelFill.setColor(labelBg);
            c.drawCircle(cx, cy, labelR, labelFill);

            if (labelBitmap != null && !labelBitmap.isRecycled()) {
                clipPath.reset();
                clipPath.addCircle(cx, cy, labelR, Path.Direction.CW);
                c.save();
                c.clipPath(clipPath);
                int bw = labelBitmap.getWidth();
                int bh = labelBitmap.getHeight();
                int side = Math.min(bw, bh);
                int sx = (bw - side) / 2;
                int sy = (bh - side) / 2;
                srcRect.set(sx, sy, sx + side, sy + side);
                dstRect.set(cx - labelR, cy - labelR, cx + labelR, cy + labelR);
                c.drawBitmap(labelBitmap, srcRect, dstRect, bmpPaint);
                c.restore();
            } else {
                letterPaint.setColor(accentColor);
                letterPaint.setTextSize(labelR * 0.95f);
                Paint.FontMetrics fm = letterPaint.getFontMetrics();
                c.drawText(fallbackLetter, cx, cy - (fm.ascent + fm.descent) * 0.5f, letterPaint);
            }

            // Accent ring around center label
            rimPaint.setStrokeWidth(Math.max(1.0f, size * 0.024f));
            rimPaint.setColor(Color.argb(175, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
            c.drawCircle(cx, cy, labelR, rimPaint);
            c.restore();

            // Center metallic collar & spindle hole
            rimPaint.setStrokeWidth(Math.max(0.8f, size * 0.02f));
            rimPaint.setColor(Color.argb(190, 235, 235, 245));
            c.drawCircle(cx, cy, spindleR + rimPaint.getStrokeWidth() * 0.45f, rimPaint);

            labelFill.setColor(holeBg);
            c.drawCircle(cx, cy, spindleR, labelFill);
        }
    }

    static class WaveSeekBar extends View {
        interface Listener {
            void onScrub(int progress);
            void onStartScrub();
            void onStopScrub(int progress);
        }

        private int max = 100;
        private int progress = 0;
        private int activeColor = Color.WHITE;
        private int trackColor = Color.DKGRAY;
        private boolean playing = false;
        private boolean lively = true;
        private boolean dragging = false;
        private float phase = 0f;
        private float ampFactor = 0f;
        private Listener listener;

        private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path wavePath = new Path();
        private final RectF thumbRect = new RectF();
        private final float density;

        WaveSeekBar(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            wavePaint.setStyle(Paint.Style.STROKE);
            wavePaint.setStrokeCap(Paint.Cap.ROUND);
            wavePaint.setStrokeJoin(Paint.Join.ROUND);
            wavePaint.setStrokeWidth(3.2f * density);

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setStrokeWidth(3.2f * density);

            thumbPaint.setStyle(Paint.Style.FILL);
        }

        void setListener(Listener l) {
            this.listener = l;
        }

        void setLively(boolean v) {
            this.lively = v;
            invalidate();
        }

        void setColors(int active, int inactive) {
            this.activeColor = active;
            this.trackColor = inactive;
            invalidate();
        }

        void setMax(int m) {
            this.max = Math.max(1, m);
            if (progress > this.max) progress = this.max;
            invalidate();
        }

        void setProgress(int p) {
            this.progress = Math.max(0, Math.min(max, p));
            invalidate();
        }

        void setPlaying(boolean isPlaying) {
            this.playing = isPlaying;
            invalidate();
        }

        void stepAnimation() {
            float target = playing ? 1f : 0f;
            boolean dirty = false;
            if (Math.abs(ampFactor - target) > 0.01f) {
                ampFactor += (target - ampFactor) * 0.22f;
                dirty = true;
            } else if (ampFactor != target) {
                ampFactor = target;
                dirty = true;
            }
            if (playing || ampFactor > 0.01f) {
                phase += lively ? 0.26f : 0.13f;
                if (phase > (float) (Math.PI * 200.0)) phase = 0f;
                dirty = true;
            }
            if (dirty) invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int desiredH = Math.round(34f * density);
            setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas c) {
            float padX = 8f * density;
            float usableW = Math.max(1f, getWidth() - padX * 2f);
            float cy = getHeight() * 0.5f;
            float frac = (float) progress / (float) Math.max(1, max);
            float thumbX = padX + usableW * frac;
            float gap = 5.5f * density;

            wavePaint.setColor(activeColor);
            trackPaint.setColor(trackColor);
            thumbPaint.setColor(activeColor);

            float activeEnd = Math.max(padX, thumbX - gap);
            if (activeEnd > padX + 1f) {
                float amp = (lively ? 3.6f : 2.1f) * density * ampFactor;
                float wavelength = 24f * density;
                float step = Math.max(2f, 2.5f * density);
                wavePath.reset();
                float x = padX;
                boolean first = true;
                while (x < activeEnd) {
                    float edgeFade = Math.min(1f, (activeEnd - x) / (10f * density));
                    float y = cy + (float) Math.sin((x / wavelength) * (Math.PI * 2.0) - phase) * amp * edgeFade;
                    if (first) {
                        wavePath.moveTo(x, y);
                        first = false;
                    } else {
                        wavePath.lineTo(x, y);
                    }
                    x += step;
                }
                wavePath.lineTo(activeEnd, cy);
                c.drawPath(wavePath, wavePaint);
            }

            float restStart = Math.min(padX + usableW, thumbX + gap);
            if (restStart < padX + usableW - 1f) {
                c.drawLine(restStart, cy, padX + usableW, cy, trackPaint);
            }

            float tw = (dragging ? 5.2f : 4.0f) * density;
            float th = (dragging ? 20f : 16f) * density;
            thumbRect.set(thumbX - tw * 0.5f, cy - th * 0.5f, thumbX + tw * 0.5f, cy + th * 0.5f);
            c.drawRoundRect(thumbRect, tw * 0.5f, tw * 0.5f, thumbPaint);
        }

        private int xToProgress(float rawX) {
            float padX = 8f * density;
            float usableW = Math.max(1f, getWidth() - padX * 2f);
            float frac = Math.max(0f, Math.min(1f, (rawX - padX) / usableW));
            return Math.round(frac * max);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                progress = xToProgress(ev.getX());
                if (listener != null) {
                    listener.onStartScrub();
                    listener.onScrub(progress);
                }
                invalidate();
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                progress = xToProgress(ev.getX());
                if (listener != null) listener.onScrub(progress);
                invalidate();
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                progress = xToProgress(ev.getX());
                if (listener != null) listener.onStopScrub(progress);
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    static class IconView extends View {
        static final int CHEVRON_DOWN = 1;
        static final int HEART_OUTLINE = 2;
        static final int HEART_FILLED = 3;
        static final int PLAY = 4;
        static final int PAUSE = 5;
        static final int PREV = 6;
        static final int NEXT = 7;
        static final int REW10 = 8;
        static final int FWD10 = 9;
        static final int SHUFFLE = 10;
        static final int REPEAT = 11;
        static final int GEAR = 12;
        static final int BACK = 13;
        static final int FOLDER = 14;
        static final int MIC = 15;
        static final int MENU = 16;
        static final int NOTE = 17;
        static final int VIDEO = 18;
        static final int SEARCH = 19;
        static final int SPARK = 20;

        private int kind;
        private int tint = Color.WHITE;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF oval = new RectF();

        IconView(Context ctx, int kind) {
            super(ctx);
            this.kind = kind;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            txt.setTextAlign(Paint.Align.CENTER);
            txt.setTypeface(Typeface.DEFAULT_BOLD);
        }

        void setIcon(int kind, int color) {
            this.kind = kind;
            this.tint = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float u = s / 24f;
            stroke.setColor(tint);
            stroke.setStrokeWidth(Math.max(2f, 2.1f * u));
            fill.setColor(tint);
            txt.setColor(tint);
            path.reset();

            if (kind == CHEVRON_DOWN) {
                path.moveTo(cx - 5.5f * u, cy - 2.4f * u);
                path.lineTo(cx, cy + 3.1f * u);
                path.lineTo(cx + 5.5f * u, cy - 2.4f * u);
                c.drawPath(path, stroke);
            } else if (kind == BACK) {
                path.moveTo(cx + 2.8f * u, cy - 5.5f * u);
                path.lineTo(cx - 2.8f * u, cy);
                path.lineTo(cx + 2.8f * u, cy + 5.5f * u);
                c.drawPath(path, stroke);
            } else if (kind == HEART_OUTLINE || kind == HEART_FILLED) {
                path.moveTo(cx, cy + 6.8f * u);
                path.cubicTo(cx - 9.0f * u, cy + 1.4f * u, cx - 8.6f * u, cy - 6.8f * u, cx - 3.6f * u, cy - 6.8f * u);
                path.cubicTo(cx - 1.3f * u, cy - 6.8f * u, cx, cy - 5.1f * u, cx, cy - 4.2f * u);
                path.cubicTo(cx, cy - 5.1f * u, cx + 1.3f * u, cy - 6.8f * u, cx + 3.6f * u, cy - 6.8f * u);
                path.cubicTo(cx + 8.6f * u, cy - 6.8f * u, cx + 9.0f * u, cy + 1.4f * u, cx, cy + 6.8f * u);
                path.close();
                c.drawPath(path, kind == HEART_FILLED ? fill : stroke);
            } else if (kind == PLAY) {
                path.moveTo(cx - 4.2f * u, cy - 6.2f * u);
                path.lineTo(cx + 6.2f * u, cy);
                path.lineTo(cx - 4.2f * u, cy + 6.2f * u);
                path.close();
                c.drawPath(path, fill);
            } else if (kind == PAUSE) {
                oval.set(cx - 5.0f * u, cy - 6.2f * u, cx - 1.5f * u, cy + 6.2f * u);
                c.drawRoundRect(oval, 1.3f * u, 1.3f * u, fill);
                oval.set(cx + 1.5f * u, cy - 6.2f * u, cx + 5.0f * u, cy + 6.2f * u);
                c.drawRoundRect(oval, 1.3f * u, 1.3f * u, fill);
            } else if (kind == PREV) {
                oval.set(cx - 6.2f * u, cy - 5.8f * u, cx - 4.1f * u, cy + 5.8f * u);
                c.drawRoundRect(oval, 1.0f * u, 1.0f * u, fill);
                path.moveTo(cx + 5.8f * u, cy - 5.8f * u);
                path.lineTo(cx - 2.6f * u, cy);
                path.lineTo(cx + 5.8f * u, cy + 5.8f * u);
                path.close();
                c.drawPath(path, fill);
            } else if (kind == NEXT) {
                oval.set(cx + 4.1f * u, cy - 5.8f * u, cx + 6.2f * u, cy + 5.8f * u);
                c.drawRoundRect(oval, 1.0f * u, 1.0f * u, fill);
                path.moveTo(cx - 5.8f * u, cy - 5.8f * u);
                path.lineTo(cx + 2.6f * u, cy);
                path.lineTo(cx - 5.8f * u, cy + 5.8f * u);
                path.close();
                c.drawPath(path, fill);
            } else if (kind == REW10 || kind == FWD10) {
                boolean rev = (kind == REW10);
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                oval.set(cx - 6.6f * u, cy - 6.4f * u, cx + 6.6f * u, cy + 6.8f * u);
                c.drawArc(oval, rev ? -135f : -45f, rev ? -270f : 270f, false, stroke);
                float ax = rev ? cx - 4.6f * u : cx + 4.6f * u;
                float ay = cy - 4.6f * u;
                path.moveTo(ax, ay - 2.4f * u);
                path.lineTo(ax, ay + 1.3f * u);
                path.lineTo(rev ? ax + 3.4f * u : ax - 3.4f * u, ay + 0.8f * u);
                c.drawPath(path, stroke);
                txt.setTextSize(6.6f * u);
                c.drawText("10", cx, cy + 2.7f * u, txt);
            } else if (kind == SHUFFLE) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                path.moveTo(cx - 6.8f * u, cy - 4.2f * u);
                path.cubicTo(cx - 1.5f * u, cy - 4.2f * u, cx + 1.5f * u, cy + 4.2f * u, cx + 6.8f * u, cy + 4.2f * u);
                c.drawPath(path, stroke);
                path.reset();
                path.moveTo(cx - 6.8f * u, cy + 4.2f * u);
                path.cubicTo(cx - 1.5f * u, cy + 4.2f * u, cx + 1.5f * u, cy - 4.2f * u, cx + 6.8f * u, cy - 4.2f * u);
                c.drawPath(path, stroke);
                path.reset();
                path.moveTo(cx + 4.4f * u, cy - 6.4f * u);
                path.lineTo(cx + 6.9f * u, cy - 4.2f * u);
                path.lineTo(cx + 4.4f * u, cy - 2.0f * u);
                path.moveTo(cx + 4.4f * u, cy + 2.0f * u);
                path.lineTo(cx + 6.9f * u, cy + 4.2f * u);
                path.lineTo(cx + 4.4f * u, cy + 6.4f * u);
                c.drawPath(path, stroke);
            } else if (kind == REPEAT) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                oval.set(cx - 6.6f * u, cy - 4.4f * u, cx + 6.6f * u, cy + 4.4f * u);
                c.drawRoundRect(oval, 4.0f * u, 4.0f * u, stroke);
                path.moveTo(cx + 2.8f * u, cy - 6.4f * u);
                path.lineTo(cx + 5.4f * u, cy - 4.4f * u);
                path.lineTo(cx + 2.8f * u, cy - 2.4f * u);
                c.drawPath(path, stroke);
            } else if (kind == GEAR) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                c.drawCircle(cx, cy, 3.0f * u, stroke);
                c.drawCircle(cx, cy, 6.2f * u, stroke);
                for (int i = 0; i < 8; i++) {
                    double ang = i * (Math.PI / 4.0);
                    float x1 = cx + (float) Math.cos(ang) * 6.2f * u;
                    float y1 = cy + (float) Math.sin(ang) * 6.2f * u;
                    float x2 = cx + (float) Math.cos(ang) * 8.3f * u;
                    float y2 = cy + (float) Math.sin(ang) * 8.3f * u;
                    c.drawLine(x1, y1, x2, y2, stroke);
                }
            } else if (kind == FOLDER) {
                stroke.setStrokeWidth(Math.max(1.7f, 1.8f * u));
                path.moveTo(cx - 7.5f * u, cy - 5.0f * u);
                path.lineTo(cx - 1.5f * u, cy - 5.0f * u);
                path.lineTo(cx + 0.5f * u, cy - 3.0f * u);
                path.lineTo(cx + 7.5f * u, cy - 3.0f * u);
                path.lineTo(cx + 7.5f * u, cy + 5.5f * u);
                path.lineTo(cx - 7.5f * u, cy + 5.5f * u);
                path.close();
                c.drawPath(path, stroke);
            } else if (kind == MENU) {
                float x0 = w * 0.16f;
                float x1 = w * 0.84f;
                c.drawLine(x0, h * 0.28f, x1, h * 0.28f, stroke);
                c.drawLine(x0, h * 0.50f, x1, h * 0.50f, stroke);
                c.drawLine(x0, h * 0.72f, x1, h * 0.72f, stroke);
            } else if (kind == MIC) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                oval.set(cx - 3.0f * u, cy - 7.4f * u, cx + 3.0f * u, cy + 0.6f * u);
                c.drawRoundRect(oval, 3.0f * u, 3.0f * u, stroke);
                oval.set(cx - 5.6f * u, cy - 3.4f * u, cx + 5.6f * u, cy + 3.4f * u);
                c.drawArc(oval, 0f, 180f, false, stroke);
                c.drawLine(cx, cy + 3.4f * u, cx, cy + 6.8f * u, stroke);
                c.drawLine(cx - 3.4f * u, cy + 6.8f * u, cx + 3.4f * u, cy + 6.8f * u, stroke);
            } else if (kind == NOTE) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                c.drawLine(cx - 2.2f * u, cy + 4.8f * u, cx - 2.2f * u, cy - 6.2f * u, stroke);
                c.drawLine(cx + 5.2f * u, cy + 3.2f * u, cx + 5.2f * u, cy - 7.4f * u, stroke);
                c.drawLine(cx - 2.2f * u, cy - 6.2f * u, cx + 5.2f * u, cy - 7.4f * u, stroke);
                c.drawCircle(cx - 4.4f * u, cy + 4.8f * u, 2.3f * u, fill);
                c.drawCircle(cx + 3.0f * u, cy + 3.2f * u, 2.3f * u, fill);
            } else if (kind == VIDEO) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                oval.set(cx - 7.6f * u, cy - 5.6f * u, cx + 7.6f * u, cy + 5.6f * u);
                c.drawRoundRect(oval, 2.6f * u, 2.6f * u, stroke);
                path.moveTo(cx - 1.8f * u, cy - 2.8f * u);
                path.lineTo(cx + 3.2f * u, cy);
                path.lineTo(cx - 1.8f * u, cy + 2.8f * u);
                path.close();
                c.drawPath(path, fill);
            } else if (kind == SEARCH) {
                stroke.setStrokeWidth(Math.max(1.8f, 1.9f * u));
                c.drawCircle(cx - 1.6f * u, cy - 1.6f * u, 5.2f * u, stroke);
                c.drawLine(cx + 2.2f * u, cy + 2.2f * u, cx + 6.8f * u, cy + 6.8f * u, stroke);
            } else if (kind == SPARK) {
                stroke.setStrokeWidth(Math.max(1.7f, 1.8f * u));
                path.moveTo(cx, cy - 7.2f * u);
                path.quadTo(cx, cy, cx + 7.2f * u, cy);
                path.quadTo(cx, cy, cx, cy + 7.2f * u);
                path.quadTo(cx, cy, cx - 7.2f * u, cy);
                path.quadTo(cx, cy, cx, cy - 7.2f * u);
                path.close();
                c.drawPath(path, stroke);
            }
        }
    }

    private final Palette[] palettes = new Palette[]{
        new Palette("Lavanda", "#141218", "#1d1a22", "#26222c", "#322c3a", "#ece6f0", "#b8afc2", "#d3bcfd", "#381e72", "#4f378a", "#f0b7c5"),
        new Palette("Salvia", "#101511", "#181f19", "#212a22", "#2c372d", "#e2e9e2", "#a6b5a7", "#a6d5b2", "#11381e", "#2a4f34", "#a7cdd8"),
        new Palette("Durazno", "#181210", "#221a17", "#2d221f", "#3a2d28", "#f2e4df", "#c2aba3", "#ffb59c", "#54210f", "#713621", "#e3c38c"),
        new Palette("Cielo", "#101419", "#171d25", "#202833", "#2a3544", "#e2e8f2", "#a4b2c7", "#9cd0ff", "#003258", "#194973", "#c4c0ea"),
        new Palette("Rosa", "#191115", "#23181d", "#2e2027", "#3b2932", "#f2e4ea", "#c4aab6", "#ffb0cc", "#571c36", "#73324d", "#f0c38e"),
        new Palette("Ámbar", "#17140e", "#211d15", "#2c261c", "#393124", "#f0eadf", "#c2b6a1", "#f4c86d", "#452e00", "#614408", "#a8d4ad"),
        new Palette("Menta", "#0e1615", "#152120", "#1c2c2b", "#253937", "#e1eeec", "#a1bab7", "#7ee0d2", "#003731", "#0c5048", "#c7bfff"),
        new Palette("Obsidiana", "#0b0b0e", "#131318", "#1b1b22", "#262630", "#f2f2f7", "#a8a8b8", "#e2e2ee", "#14141c", "#323240", "#9cd0ff")
    };
    private int themeIdx = 0;
    private int bgDimPct = 65;
    private boolean smoothFade = true;
    private boolean livelyWave = true;
    private boolean autoOnlineMeta = true;
    private long sleepEndMs = 0L;
    private int activeSleepMins = 0;
    private Bitmap customBgBitmap;

    private final List<Track> allTracks = new ArrayList<>();
    private final List<Track> shownTracks = new ArrayList<>();
    private final Set<String> favIds = new HashSet<>();
    private final Set<String> hiddenFolders = new HashSet<>();
    private final Set<String> extraTrees = new HashSet<>();
    private final Map<Long, Bitmap> thumbCache = new HashMap<>();
    private final Map<Long, Bitmap> fullArtCache = new HashMap<>();
    private final Set<Long> noArtIds = new HashSet<>();
    private final Set<String> blockedOnlineCoverIds = new HashSet<>();
    private final ExecutorService artPool = Executors.newFixedThreadPool(2);
    private final ExecutorService netPool = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Random rng = new Random();
    private final float[] speeds = new float[]{0.75f, 1.0f, 1.25f, 1.5f};

    private SharedPreferences prefs;
    private static MediaPlayer mp;
    private static Track currentTrack;
    private static boolean isPlaying = false;
    private boolean shuffle = false;
    private boolean repeat = false;
    private int speedIdx = 1;
    private int activeTab = 0;
    private String query = "";
    private boolean scrubbing = false;

    private FrameLayout root;
    private ImageView customBgView;
    private View customBgScrim;
    private LinearLayout libraryView;
    private LinearLayout settingsView;
    private LinearLayout settingsContent;
    private FrameLayout settingsBtnWrap;
    private IconView settingsBtnIcon;
    private FrameLayout settingsBackWrap;
    private IconView settingsBackIcon;
    private TextView settingsTitleTv;
    private LinearLayout playerView;
    private LinearLayout miniBar;
    private EditText searchBox;
    private static final class VideoItem {
        final Uri uri;
        final String title;
        final long durationMs;
        VideoItem(Uri uri, String title, long durationMs) {
            this.uri = uri;
            this.title = title;
            this.durationMs = durationMs;
        }
    }

    private TextView tabAll;
    private static final class OnlineTrack {
        final String id;
        final String title;
        final String artist;
        final int durationSecs;
        final long playCount;
        final String externalUrl;
        OnlineTrack(String id, String title, String artist, int durationSecs, long playCount, String externalUrl) {
            this.id = id;
            this.title = title;
            this.artist = artist;
            this.durationSecs = durationSecs;
            this.playCount = playCount;
            this.externalUrl = externalUrl;
        }
    }

    private TextView tabMp4;
    private TextView tabBetaSearch;
    private FrameLayout drawerBackdrop;
    private LinearLayout drawerPanel;
    private FrameLayout menuBtnWrap;
    private IconView menuBtnIcon;
    private FrameLayout changelogOverlay;
    private LinearLayout changelogCard;
    private LinearLayout onlineSearchView;
    private EditText onlineSearchInput;
    private LinearLayout onlineResultsBox;
    private LinearLayout mp4LibraryView;
    private LinearLayout mp4ListBox;
    private FrameLayout videoPlayerOverlay;
    private VideoView videoView;
    private LinearLayout videoHudTop;
    private LinearLayout videoHudBottom;
    private TextView videoTitleTv;
    private TextView videoCurTimeTv;
    private TextView videoTotTimeTv;
    private View videoProgFill;
    private FrameLayout videoPlayBtn;
    private IconView videoPlayIcon;
    private boolean videoControlsVisible = true;
    private boolean videoScrubbing = false;
    private int videoSeekTargetMs = 0;
    private long videoSeekHoldUntilMs = 0L;
    private MediaPlayer videoMediaPlayer;
    private float videoSpeed = 1.0f;
    private TextView videoSpeedBtn;
    private int appearanceMode = 0;
    private String appLang = "es";
    private String tr(String es, String en) { return "en".equals(appLang) ? en : es; }
    private boolean visualizerOn = true;
    private MiniVisualizerView miniVisualizer;
    private TextView vizToggleBtn;
    private TextView eqToggleBtn;
    private FrameLayout eqOverlay;
    private LinearLayout eqCard;
    private Equalizer audioEq;
    private int audioEqSessionId = -1;
    private int eqPresetIdx = 0;
    private final short[] eqBandLevels = new short[]{0, 0, 0, 0, 0};
    private View homeGrabberBar;
    private float playerDragStartY = 0f;
    private boolean playerDragging = false;

    static class MiniVisualizerView extends View {
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float[] heights = new float[32];
        private int barColor = Color.WHITE;
        private boolean active = false;

        MiniVisualizerView(Context ctx) {
            super(ctx);
            for (int i = 0; i < heights.length; i++) {
                float env = 1.0f - 0.78f * Math.abs((i - 15.5f) / 15.5f);
                heights[i] = Math.max(0.12f, 0.48f * env * (0.55f + 0.45f * (float) Math.abs(Math.sin(i * 0.9f))));
            }
        }

        void setColor(int c) {
            barColor = c;
            invalidate();
        }

        void tick(boolean playing, long posMs) {
            active = playing;
            float t = posMs / 1000f;
            float mid = (heights.length - 1) * 0.5f;
            for (int i = 0; i < heights.length; i++) {
                float env = 1.0f - 0.76f * Math.abs((i - mid) / mid);
                float target;
                if (playing) {
                    float w1 = (float) Math.abs(Math.sin(t * (3.2f + (i % 6) * 0.65f) + i * 0.52f));
                    float w2 = (float) Math.abs(Math.cos(t * (2.0f + (i % 4) * 0.85f) - i * 0.34f));
                    target = Math.max(0.10f, Math.min(1.0f, (0.24f + 0.76f * (w1 * 0.6f + w2 * 0.4f)) * env));
                } else {
                    target = Math.max(0.10f, 0.32f * env);
                }
                heights[i] = heights[i] + (target - heights[i]) * (target > heights[i] ? 0.42f : 0.20f);
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            int n = heights.length;
            float gap = Math.max(2f, w / (n * 3.1f));
            float bw = Math.max(2f, (w - gap * (n - 1)) / n);
            for (int i = 0; i < n; i++) {
                float bh = Math.max(bw, h * heights[i]);
                float x = i * (bw + gap);
                float y = (h - bh) * 0.5f;
                int alpha = active ? (155 + Math.round(95 * heights[i])) : 90;
                barPaint.setColor((alpha << 24) | (barColor & 0x00FFFFFF));
                rect.set(x, y, x + bw, y + bh);
                c.drawRoundRect(rect, bw * 0.5f, bw * 0.5f, barPaint);
            }
        }
    }
    private View videoProgThumb;
    private String lyricsSyncLabel = "Sincronizada";
    private TextView tabFavs;
    private ListView listView;
    private TrackAdapter adapter;

    private VinylDiscView miniDisc;
    private TextView miniTitle;
    private TextView miniArtist;
    private FrameLayout miniPlayWrap;
    private IconView miniPlayIcon;

    private FrameLayout backBtnWrap;
    private IconView backIcon;
    private FrameLayout favBtnWrap;
    private IconView favIcon;
    private ImageView bigArt;
    private TextView bigArtLetter;
    private TextView coverPickBtn;
    private TextView onlineArtBtn;
    private FrameLayout lyricsWrap;
    private IconView lyricsIcon;
    private TextView updateBanner;
    private String latestReleaseUrl = "https://github.com/astoodalejandro79-dot/Onda-Player/releases/latest";
    private static final class RhythmDotsView extends View {
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float phase = 0f;
        private boolean beating = false;

        RhythmDotsView(Context ctx) {
            super(ctx);
            dotPaint.setColor(Color.WHITE);
        }

        void step(boolean active) {
            beating = active;
            phase = active ? (phase + 0.16f) : 0f;
            if (getVisibility() == View.VISIBLE) {
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float baseR = Math.min(w / 10.5f, h * 0.24f);
            float spacing = baseR * 3.1f;
            float cx0 = (w * 0.5f) - spacing;
            float cy = h * 0.5f;
            for (int i = 0; i < 3; i++) {
                float wave = beating ? (float) Math.sin(phase - (i * 0.95f)) : 0f;
                float norm = (wave + 1f) * 0.5f;
                float r = baseR * (0.76f + 0.34f * norm);
                float dy = beating ? (-wave * baseR * 0.55f) : 0f;
                int alpha = Math.round(115 + 140 * norm);
                dotPaint.setAlpha(alpha);
                canvas.drawCircle(cx0 + i * spacing, cy + dy, r, dotPaint);
            }
        }
    }

    private static final class LyricLine {
        final int timeMs;
        final String text;
        final boolean isBreak;
        View view;
        TextView glyphView;
        int lastLitChars = -1;
        LyricLine(int timeMs, String text, boolean isBreak) {
            this.timeMs = timeMs;
            this.text = text;
            this.isBreak = isBreak;
        }
    }

    private LinearLayout lyricsPanel;
    private TextView lyricsBodyTv;
    private TextView lyricsTitleTv;
    private TextView lyricsArtistTv;
    private TextView lyricsModeBadge;
    private ScrollView lyricsScroll;
    private LinearLayout lyricsLinesBox;
    private TextView lyricsCurTimeTv;
    private TextView lyricsTotTimeTv;
    private View lyricsProgFill;
    private FrameLayout lyricsPlayWrap;
    private IconView lyricsPlayIcon;
    private RhythmDotsView lyricsRhythmDots;
    private TextView lyricsSyncMinusBtn;
    private TextView lyricsSyncPlusBtn;
    private int currentLyricOffsetMs = 0;
    private final List<LyricLine> activeLyricLines = new ArrayList<>();
    private boolean lyricsSynced = false;
    private int lastActiveLyricIdx = -1;
    private long lastUserLyricTouchMs = 0L;
    private float noteAnimPhase = 0f;
    private int lyricSizeMode = 1;
    private boolean lyricAlignCenter = false;
    private int artCornerMode = 0;
    private boolean liquidGlassBeta = false;
    private VinylDiscView bigVinylDisc;
    private boolean quickLyricsEnabled = true;
    private boolean libraryStyleModern = false;
    private LinearLayout quickLyricsBox;
    private TextView qlPrevTv;
    private TextView qlCurTv;
    private TextView qlNextTv;
    private FrameLayout splashOverlay;
    private FrameLayout bigArtWrap;
    private TextView nowTitle;
    private TextView nowArtist;
    private TextView nowAlbum;
    private WaveSeekBar waveSeek;
    private TextView curTimeTv;
    private TextView totTimeTv;

    private FrameLayout rewWrap;
    private IconView rewIcon;
    private FrameLayout prevWrap;
    private IconView prevIcon;
    private FrameLayout playWrap;
    private IconView playIcon;
    private FrameLayout nextWrap;
    private IconView nextIcon;
    private FrameLayout fwdWrap;
    private IconView fwdIcon;

    private FrameLayout shuffleWrap;
    private IconView shuffleIcon;
    private TextView speedBtn;
    private FrameLayout repeatWrap;
    private IconView repeatIcon;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (waveSeek != null) {
                waveSeek.stepAnimation();
            }
            if (miniDisc != null) {
                miniDisc.step();
            }
            if (lyricsRhythmDots != null) {
                lyricsRhythmDots.step(isPlaying);
            }
            stepActiveMusicalNote();
            updateVideoPlayerProgress();
            if (visualizerOn && miniVisualizer != null && playerView != null && playerView.getVisibility() == View.VISIBLE) {
                long mpos = 0L;
                try { if (mp != null) mpos = mp.getCurrentPosition(); } catch (Exception ignored) {}
                miniVisualizer.tick(isPlaying, mpos);
            }
            if (bigVinylDisc != null && artCornerMode == 3 && playerView != null && playerView.getVisibility() == View.VISIBLE) {
                bigVinylDisc.setSpinning(isPlaying);
                bigVinylDisc.step();
            }
            if (quickLyricsEnabled && quickLyricsBox != null && playerView != null && playerView.getVisibility() == View.VISIBLE) {
                int qpos = 0;
                try { if (mp != null) qpos = Math.max(0, mp.getCurrentPosition()); } catch (Exception ignored) {}
                updateQuickLyricsPreview(qpos);
            }
            if (sleepEndMs > 0L && System.currentTimeMillis() >= sleepEndMs) {
                sleepEndMs = 0L;
                activeSleepMins = 0;
                if (mp != null && isPlaying) {
                    togglePlayPause();
                }
                if (settingsView != null && settingsView.getVisibility() == View.VISIBLE) {
                    rebuildSettingsContent();
                }
            }
            if (mp != null && currentTrack != null && !scrubbing) {
                try {
                    if (mp.isPlaying()) {
                        int pos = mp.getCurrentPosition();
                        int dur = Math.max(1, mp.getDuration());
                        waveSeek.setMax(dur);
                        waveSeek.setProgress(pos);
                        curTimeTv.setText(fmt(pos));
                        totTimeTv.setText(fmt(dur));
                        updateSyncedLyricsProgress(pos, dur);
                    }
                } catch (Exception ignored) {}
            }
            ui.postDelayed(this, 33);
        }
    };

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private GradientDrawable pill(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable outlinedPill(int fillColor, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(dp(strokeDp), strokeColor);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private RippleDrawable roundedCardRipple(int fillColor, int rippleColor, int radiusDp) {
        GradientDrawable content = pill(fillColor, radiusDp);
        GradientDrawable mask = pill(Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    private int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private File customCoverFile(long trackId) {
        File dir = new File(getFilesDir(), "covers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, trackId + ".jpg");
    }

    private File rustCoverDir() {
        File dir = new File(getFilesDir(), "rust_art_v6");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File rustCoverFile(long trackId) {
        return new File(rustCoverDir(), trackId + ".img");
    }

    private File onlineCoverDir() {
        File dir = new File(getFilesDir(), "online_covers_v1");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File onlineCoverFile(long trackId) {
        return new File(onlineCoverDir(), trackId + ".img");
    }

    private File lyricsFile(long trackId) {
        File dir = new File(getFilesDir(), "lyrics_v10");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, trackId + ".txt");
    }

    private File customBgFile() {
        return new File(getFilesDir(), "custom_bg.jpg");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        prefs = getSharedPreferences("onda_native", MODE_PRIVATE);
        Set<String> savedBlockedCovers = prefs.getStringSet("blocked_online_covers", null);
        if (savedBlockedCovers != null) blockedOnlineCoverIds.addAll(savedBlockedCovers);
        lyricSizeMode = prefs.getInt("lyric_size_mode", 1);
        lyricAlignCenter = prefs.getBoolean("lyric_align_center", false);
        artCornerMode = prefs.getInt("art_corner_mode", 0);
        liquidGlassBeta = prefs.getBoolean("liquid_glass_beta", false);
        quickLyricsEnabled = prefs.getBoolean("quick_lyrics_inline", true);
        libraryStyleModern = prefs.getBoolean("library_style_modern", false);
        themeIdx = prefs.getInt("theme", 0) % palettes.length;
        appearanceMode = prefs.getInt("appearance_mode", 0);
        String sysLang = Locale.getDefault().getLanguage();
        appLang = prefs.getString("app_lang", "en".equals(sysLang) ? "en" : "es");
        PlaybackService.englishUi = "en".equals(appLang);
        eqPresetIdx = prefs.getInt("eq_preset", 0);
        for (int bi = 0; bi < 5; bi++) {
            eqBandLevels[bi] = (short) prefs.getInt("eq_band_" + bi, 0);
        }
        bgDimPct = prefs.getInt("bg_dim", 65);
        smoothFade = prefs.getBoolean("smooth_fade", true);
        livelyWave = prefs.getBoolean("lively_wave", true);
        autoOnlineMeta = prefs.getBoolean("auto_online", true);

        Set<String> savedFavs = prefs.getStringSet("favs", null);
        if (savedFavs != null) favIds.addAll(savedFavs);
        Set<String> savedHidden = prefs.getStringSet("hidden_folders", null);
        if (savedHidden != null) hiddenFolders.addAll(savedHidden);
        Set<String> savedTrees = prefs.getStringSet("extra_trees", null);
        if (savedTrees != null) extraTrees.addAll(savedTrees);

        buildUi();
        loadSavedCustomBackground();
        applyPalette();
        setContentView(root);
        ui.post(ticker);
        checkForAppUpdate();

        PlaybackService.listener = new PlaybackService.ControlListener() {
            public void onTogglePlay() { ui.post(() -> togglePlayPause()); }
            public void onPrev() { ui.post(() -> skipTrack(-1)); }
            public void onNext() { ui.post(() -> skipTrack(1)); }
            public void onSeekTo(int posMs) {
                ui.post(() -> {
                    try {
                        if (mp != null) {
                            mp.seekTo(Math.max(0, posMs));
                            pushMediaNotification();
                        }
                    } catch (Exception ignored) {}
                });
            }
        };
        handleIncomingMediaIntent(getIntent());

        if (currentTrack != null) {
            nowTitle.setText(currentTrack.title);
            nowArtist.setText(currentTrack.artist);
            nowAlbum.setText(currentTrack.album);
            miniTitle.setText(currentTrack.title);
            miniArtist.setText(currentTrack.artist);
            miniBar.setVisibility(View.VISIBLE);
            bindArt(currentTrack, bigArt, bigArtLetter, true);
            bindMiniDisc(currentTrack);
            animateArtState();
        }

        List<String> needed = new ArrayList<>();
        String audioPerm = Build.VERSION.SDK_INT >= 33
            ? Manifest.permission.READ_MEDIA_AUDIO
            : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(audioPerm) != PackageManager.PERMISSION_GRANTED) {
            needed.add(audioPerm);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), 10);
        }
        if (checkSelfPermission(audioPerm) == PackageManager.PERMISSION_GRANTED) {
            loadDeviceMusic();
        }
    }

    private void loadSavedCustomBackground() {
        File f = customBgFile();
        if (f.exists() && f.length() > 32) {
            Bitmap b = decodeFileSampled(f.getAbsolutePath(), 1440);
            customBgBitmap = b;
            customBgView.setImageBitmap(b);
            customBgView.setVisibility(b != null ? View.VISIBLE : View.GONE);
            customBgScrim.setVisibility(b != null ? View.VISIBLE : View.GONE);
        } else {
            customBgBitmap = null;
            customBgView.setImageDrawable(null);
            customBgView.setVisibility(View.GONE);
            customBgScrim.setVisibility(View.GONE);
        }
    }

    private TextView makePillBtn(String text, int padH, int padV, float sizeSp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        return tv;
    }

    private FrameLayout makeIconCircle(int iconKind, int iconDp) {
        FrameLayout box = new FrameLayout(this);
        IconView iv = new IconView(this, iconKind);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER);
        box.addView(iv, lp);
        box.setTag(iv);
        return box;
    }

    private void buildUi() {
        root = new FrameLayout(this);

        customBgView = new ImageView(this);
        customBgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        customBgView.setVisibility(View.GONE);
        root.addView(customBgView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        customBgScrim = new View(this);
        customBgScrim.setVisibility(View.GONE);
        root.addView(customBgScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        libraryView = new LinearLayout(this);
        libraryView.setOrientation(LinearLayout.VERTICAL);
        libraryView.setPadding(dp(14), dp(14), dp(14), dp(88));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        menuBtnWrap = makeIconCircle(IconView.MENU, 20);
        menuBtnIcon = (IconView) menuBtnWrap.getTag();
        menuBtnWrap.setOnClickListener(v -> openDrawerMenu());
        topRow.addView(menuBtnWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView brandTitle = new TextView(this);
        brandTitle.setText("Kyoto");
        brandTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        brandTitle.setTypeface(Typeface.DEFAULT_BOLD);
        brandTitle.setPadding(dp(10), 0, dp(6), 0);
        topRow.addView(brandTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tabAll = makePillBtn("Canciones", 13, 7, 11.5f);
        tabFavs = makePillBtn("Favoritos", 13, 7, 11.5f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.setMargins(dp(6), 0, 0, 0);
        topRow.addView(tabAll, tLp);
        topRow.addView(tabFavs, tLp);

        tabMp4 = makePillBtn("MP4", 12, 7, 11f);
        tabBetaSearch = makePillBtn("BETA", 12, 7, 11f);
        settingsBtnWrap = makeIconCircle(IconView.GEAR, 20);
        settingsBtnIcon = (IconView) settingsBtnWrap.getTag();
        libraryView.addView(topRow);

        updateBanner = makePillBtn("", 14, 8, 12);
        updateBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ubLp.setMargins(0, dp(10), 0, 0);
        updateBanner.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(latestReleaseUrl)));
            } catch (Exception ignored) {}
        });
        libraryView.addView(updateBanner, ubLp);

        searchBox = new EditText(this);
        searchBox.setHint("Buscar canción o artista...");
        searchBox.setSingleLine(true);
        searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        searchBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.setMargins(0, dp(12), 0, dp(10));
        libraryView.addView(searchBox, sLp);

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(8));
        listView.setSelector(android.R.color.transparent);
        listView.setCacheColorHint(Color.TRANSPARENT);
        adapter = new TrackAdapter();
        listView.setAdapter(adapter);
        libraryView.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(libraryView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        settingsView = new LinearLayout(this);
        settingsView.setOrientation(LinearLayout.VERTICAL);
        settingsView.setPadding(dp(16), dp(14), dp(16), dp(24));
        settingsView.setVisibility(View.GONE);

        LinearLayout sTop = new LinearLayout(this);
        sTop.setOrientation(LinearLayout.HORIZONTAL);
        sTop.setGravity(Gravity.CENTER_VERTICAL);
        settingsBackWrap = makeIconCircle(IconView.BACK, 20);
        settingsBackIcon = (IconView) settingsBackWrap.getTag();
        settingsBackWrap.setOnClickListener(v -> closeSettingsScreen());
        sTop.addView(settingsBackWrap, new LinearLayout.LayoutParams(dp(42), dp(42)));

        settingsTitleTv = new TextView(this);
        settingsTitleTv.setText("Ajustes");
        settingsTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        settingsTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        settingsTitleTv.setPadding(dp(12), 0, 0, 0);
        sTop.addView(settingsTitleTv);
        settingsView.addView(sTop, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView settingsScroll = new ScrollView(this);
        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsContent.setPadding(0, dp(14), 0, dp(24));
        settingsScroll.addView(settingsContent);
        settingsView.addView(settingsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(settingsView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        miniBar = new LinearLayout(this);
        miniBar.setOrientation(LinearLayout.HORIZONTAL);
        miniBar.setGravity(Gravity.CENTER_VERTICAL);
        miniBar.setPadding(dp(8), dp(6), dp(10), dp(6));
        miniBar.setVisibility(View.GONE);

        miniDisc = new VinylDiscView(this);
        miniBar.addView(miniDisc, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout miniTexts = new LinearLayout(this);
        miniTexts.setOrientation(LinearLayout.VERTICAL);
        miniTexts.setPadding(dp(11), 0, dp(8), 0);
        miniTitle = new TextView(this);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        miniTitle.setTypeface(Typeface.DEFAULT_BOLD);
        miniArtist = new TextView(this);
        miniArtist.setSingleLine(true);
        miniArtist.setEllipsize(TextUtils.TruncateAt.END);
        miniArtist.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        miniTexts.addView(miniTitle);
        miniTexts.addView(miniArtist);
        miniBar.addView(miniTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        miniPlayWrap = makeIconCircle(IconView.PLAY, 20);
        miniPlayIcon = (IconView) miniPlayWrap.getTag();
        miniBar.addView(miniPlayWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));
        miniBar.setOnClickListener(v -> openPlayerScreen());
        miniPlayWrap.setOnClickListener(v -> togglePlayPause());

        FrameLayout.LayoutParams mLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        mLp.setMargins(dp(12), 0, dp(12), dp(12));
        root.addView(miniBar, mLp);

        playerView = new LinearLayout(this);
        playerView.setOrientation(LinearLayout.VERTICAL);
        playerView.setGravity(Gravity.CENTER_HORIZONTAL);
        playerView.setPadding(dp(20), dp(16), dp(20), dp(24));
        playerView.setVisibility(View.GONE);

        FrameLayout grabZone = new FrameLayout(this);
        homeGrabberBar = new View(this);
        homeGrabberBar.setBackground(pill(Color.parseColor("#7AFFFFFF"), 99));
        grabZone.addView(homeGrabberBar, new FrameLayout.LayoutParams(dp(44), dp(5), Gravity.CENTER));
        grabZone.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                playerDragStartY = ev.getRawY();
                playerDragging = false;
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                float dy = Math.max(0f, ev.getRawY() - playerDragStartY);
                if (dy > dp(6)) playerDragging = true;
                playerView.setTranslationY(dy);
                float sc = Math.max(0.94f, 1f - (dy / 2200f));
                playerView.setScaleX(sc);
                playerView.setScaleY(sc);
                playerView.setAlpha(Math.max(0.55f, 1f - (dy / 900f)));
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                float dy = Math.max(0f, ev.getRawY() - playerDragStartY);
                if (!playerDragging || dy > dp(74)) {
                    closePlayerScreen();
                } else {
                    playerView.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(240).setInterpolator(new OvershootInterpolator(1.05f)).start();
                }
                playerDragging = false;
                return true;
            }
            return false;
        });
        playerView.addView(grabZone, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        LinearLayout pTop = new LinearLayout(this);
        pTop.setOrientation(LinearLayout.HORIZONTAL);
        pTop.setGravity(Gravity.CENTER_VERTICAL);
        backBtnWrap = new FrameLayout(this);
        backIcon = new IconView(this, IconView.NOTE);
        backBtnWrap.setVisibility(View.INVISIBLE);
        pTop.addView(backBtnWrap, new LinearLayout.LayoutParams(dp(38), dp(34)));

        nowAlbum = new TextView(this);
        nowAlbum.setGravity(Gravity.CENTER);
        nowAlbum.setSingleLine(true);
        nowAlbum.setEllipsize(TextUtils.TruncateAt.END);
        nowAlbum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        nowAlbum.setAlpha(0.70f);
        nowAlbum.setPadding(dp(8), 0, dp(8), 0);
        pTop.addView(nowAlbum, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView moreMenuBtn = new TextView(this);
        moreMenuBtn.setText("⋮");
        moreMenuBtn.setGravity(Gravity.CENTER);
        moreMenuBtn.setTextColor(Color.WHITE);
        moreMenuBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        moreMenuBtn.setOnClickListener(v -> openPlayerOptionsDialog());
        pTop.addView(moreMenuBtn, new LinearLayout.LayoutParams(dp(38), dp(34)));
        playerView.addView(pTop, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bigArtWrap = new FrameLayout(this);
        bigArtLetter = new TextView(this);
        bigArtLetter.setGravity(Gravity.CENTER);
        bigArtLetter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64);
        bigArtLetter.setTypeface(Typeface.DEFAULT_BOLD);
        bigArtWrap.addView(bigArtLetter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bigArt = new ImageView(this);
        bigArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bigArtWrap.addView(bigArt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bigVinylDisc = new VinylDiscView(this);
        bigVinylDisc.setVisibility(View.GONE);
        bigArtWrap.addView(bigVinylDisc, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        coverPickBtn = makePillBtn("Portada", 10, 6, 11);
        coverPickBtn.setTextColor(Color.WHITE);
        coverPickBtn.setBackground(pill(Color.parseColor("#38FFFFFF"), 99));
        coverPickBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_COVER);
        });
        coverPickBtn.setOnLongClickListener(v -> {
            if (currentTrack != null) {
                long id = currentTrack.id;
                File custom = customCoverFile(id);
                if (custom.exists()) custom.delete();
                fullArtCache.remove(id);
                thumbCache.remove(id);
                noArtIds.remove(id);
                bindArt(currentTrack, bigArt, bigArtLetter, true);
                bindMiniDisc(currentTrack);
                adapter.notifyDataSetChanged();
            }
            return true;
        });

        onlineArtBtn = makePillBtn("HD online", 10, 6, 11);
        onlineArtBtn.setTextColor(Color.WHITE);
        onlineArtBtn.setBackground(pill(Color.parseColor("#38FFFFFF"), 99));
        onlineArtBtn.setOnClickListener(v -> {
            if (currentTrack != null) {
                toggleOnlineCoverForTrack(currentTrack);
            }
        });

        applyCoverCornerOutline();

        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(dp(220), dp(220));
        aLp.setMargins(0, dp(6), 0, dp(8));
        playerView.addView(bigArtWrap, aLp);

        onlineArtBtn.setBackground(pill(Color.parseColor("#2BFFFFFF"), 99));
        onlineArtBtn.setPadding(dp(12), dp(5), dp(12), dp(5));
        onlineArtBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hdLp.setMargins(0, 0, 0, dp(8));
        playerView.addView(onlineArtBtn, hdLp);

        nowTitle = new TextView(this);
        nowTitle.setGravity(Gravity.CENTER);
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        nowTitle.setTypeface(Typeface.DEFAULT_BOLD);
        playerView.addView(nowTitle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        nowArtist = new TextView(this);
        nowArtist.setGravity(Gravity.CENTER);
        nowArtist.setSingleLine(true);
        nowArtist.setEllipsize(TextUtils.TruncateAt.END);
        nowArtist.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.setMargins(0, dp(3), 0, dp(14));
        playerView.addView(nowArtist, arLp);

        miniVisualizer = new MiniVisualizerView(this);
        miniVisualizer.setVisibility(visualizerOn ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams mvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        mvLp.setMargins(dp(8), 0, dp(8), dp(2));
        playerView.addView(miniVisualizer, mvLp);

        waveSeek = new WaveSeekBar(this);
        waveSeek.setLively(livelyWave);
        playerView.addView(waveSeek, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        curTimeTv = new TextView(this);
        curTimeTv.setText("0:00");
        curTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        totTimeTv = new TextView(this);
        totTimeTv.setText("0:00");
        totTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        times.addView(curTimeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(totTimeTv);
        LinearLayout.LayoutParams tmLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tmLp.setMargins(dp(8), dp(2), dp(8), dp(8));
        playerView.addView(times, tmLp);

        quickLyricsBox = new LinearLayout(this);
        quickLyricsBox.setOrientation(LinearLayout.VERTICAL);
        quickLyricsBox.setGravity(Gravity.CENTER_HORIZONTAL);
        quickLyricsBox.setPadding(dp(12), dp(6), dp(12), dp(8));
        quickLyricsBox.setVisibility(quickLyricsEnabled ? View.VISIBLE : View.GONE);
        qlPrevTv = new TextView(this);
        qlPrevTv.setGravity(Gravity.CENTER);
        qlPrevTv.setSingleLine(true);
        qlPrevTv.setEllipsize(TextUtils.TruncateAt.END);
        qlPrevTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        qlPrevTv.setAlpha(0.50f);
        qlCurTv = new TextView(this);
        qlCurTv.setGravity(Gravity.CENTER);
        qlCurTv.setSingleLine(true);
        qlCurTv.setEllipsize(TextUtils.TruncateAt.END);
        qlCurTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        qlCurTv.setTypeface(Typeface.DEFAULT_BOLD);
        qlNextTv = new TextView(this);
        qlNextTv.setGravity(Gravity.CENTER);
        qlNextTv.setSingleLine(true);
        qlNextTv.setEllipsize(TextUtils.TruncateAt.END);
        qlNextTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        qlNextTv.setAlpha(0.50f);
        quickLyricsBox.addView(qlPrevTv);
        quickLyricsBox.addView(qlCurTv);
        quickLyricsBox.addView(qlNextTv);
        quickLyricsBox.setOnClickListener(v -> toggleLyricsPanel());
        LinearLayout.LayoutParams qlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlLp.setMargins(0, 0, 0, dp(8));
        playerView.addView(quickLyricsBox, qlLp);

        LinearLayout primaryControls = new LinearLayout(this);
        primaryControls.setOrientation(LinearLayout.HORIZONTAL);
        primaryControls.setGravity(Gravity.CENTER);

        prevWrap = makeIconCircle(IconView.PREV, 22);
        prevIcon = (IconView) prevWrap.getTag();
        rewWrap = makeIconCircle(IconView.REW10, 24);
        rewIcon = (IconView) rewWrap.getTag();
        playWrap = makeIconCircle(IconView.PAUSE, 28);
        playIcon = (IconView) playWrap.getTag();
        fwdWrap = makeIconCircle(IconView.FWD10, 24);
        fwdIcon = (IconView) fwdWrap.getTag();
        nextWrap = makeIconCircle(IconView.NEXT, 22);
        nextIcon = (IconView) nextWrap.getTag();

        shuffleWrap = makeIconCircle(IconView.SHUFFLE, 19);
        shuffleIcon = (IconView) shuffleWrap.getTag();
        repeatWrap = makeIconCircle(IconView.REPEAT, 19);
        repeatIcon = (IconView) repeatWrap.getTag();
        View[] mainRow = new View[]{shuffleWrap, prevWrap, playWrap, nextWrap, repeatWrap};
        for (View b : mainRow) {
            boolean isMain = (b == playWrap);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(isMain ? 60 : 44), dp(isMain ? 60 : 44));
            bLp.setMargins(dp(7), 0, dp(7), 0);
            primaryControls.addView(b, bLp);
        }
        playerView.addView(primaryControls);

        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        utilRow.setGravity(Gravity.CENTER_VERTICAL);
        speedBtn = makePillBtn("1×", 8, 5, 10.5f);
        vizToggleBtn = makePillBtn("Viz", 8, 5, 10.5f);
        eqToggleBtn = makePillBtn("EQ", 8, 5, 10.5f);
        eqToggleBtn.setOnClickListener(v -> openEqModal());
        favBtnWrap = makeIconCircle(IconView.HEART_OUTLINE, 24);
        favIcon = (IconView) favBtnWrap.getTag();
        favBtnWrap.setOnClickListener(v -> toggleFavorite());
        lyricsWrap = makeIconCircle(IconView.MIC, 24);
        lyricsIcon = (IconView) lyricsWrap.getTag();
        lyricsWrap.setOnClickListener(v -> toggleLyricsPanel());

        TextView volIcon = new TextView(this);
        volIcon.setText("♪");
        volIcon.setTextColor(Color.parseColor("#F0FFFFFF"));
        volIcon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        volIcon.setPadding(dp(2), 0, dp(8), 0);
        utilRow.addView(volIcon);

        final AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        final float[] volFrac = new float[]{
            am != null
                ? Math.max(0f, Math.min(1f, am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))))
                : 0.7f
        };
        final View volBar = new View(this) {
            private final Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint fgP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF r = new RectF();
            @Override
            protected void onDraw(Canvas c) {
                int w = getWidth();
                int h = getHeight();
                if (w <= 0 || h <= 0) return;
                float barH = dp(8);
                float top = (h - barH) * 0.5f;
                float rad = barH * 0.5f;
                bgP.setColor(Color.parseColor("#4DFFFFFF"));
                r.set(0f, top, w, top + barH);
                c.drawRoundRect(r, rad, rad, bgP);
                float fw = Math.max(0f, Math.min(w, w * volFrac[0]));
                if (fw > 1f) {
                    fgP.setColor(Color.WHITE);
                    r.set(0f, top, fw, top + barH);
                    c.drawRoundRect(r, rad, rad, fgP);
                }
            }
        };
        volBar.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE || act == MotionEvent.ACTION_UP) {
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                float f = Math.max(0f, Math.min(1f, ev.getX() / (float) Math.max(1, v.getWidth())));
                volFrac[0] = f;
                v.invalidate();
                if (am != null) {
                    int maxV = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    try { am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(f * maxV), 0); } catch (Exception ignored) {}
                }
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        vbLp.setMargins(dp(2), 0, dp(10), 0);
        utilRow.addView(volBar, vbLp);

        eqToggleBtn.setBackground(null);
        eqToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        eqToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        eqToggleBtn.setPadding(dp(6), dp(4), dp(6), dp(4));
        LinearLayout.LayoutParams uEq = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        uEq.setMargins(0, 0, dp(4), 0);
        utilRow.addView(eqToggleBtn, uEq);
        LinearLayout.LayoutParams uIcon = new LinearLayout.LayoutParams(dp(42), dp(42));
        uIcon.setMargins(dp(1), 0, dp(1), 0);
        utilRow.addView(favBtnWrap, uIcon);
        utilRow.addView(lyricsWrap, uIcon);

        // Scale up ALL player icons except Play/Pause to crisp 28dp
        IconView[] enlarged = new IconView[]{shuffleIcon, prevIcon, nextIcon, repeatIcon, favIcon, lyricsIcon};
        for (IconView iv : enlarged) {
            if (iv != null) {
                iv.setLayoutParams(new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
            }
        }

        LinearLayout.LayoutParams urLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        urLp.setMargins(0, dp(16), 0, 0);
        playerView.addView(utilRow, urLp);

        root.addView(playerView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        lyricsPanel = new LinearLayout(this);
        lyricsPanel.setOrientation(LinearLayout.VERTICAL);
        lyricsPanel.setPadding(dp(20), dp(18), dp(20), dp(22));
        lyricsPanel.setVisibility(View.GONE);
        lyricsPanel.setClickable(true);
        lyricsPanel.setFocusable(true);

        LinearLayout lyrTopBar = new LinearLayout(this);
        lyrTopBar.setOrientation(LinearLayout.HORIZONTAL);
        lyrTopBar.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout lyrCloseWrap = makeIconCircle(IconView.CHEVRON_DOWN, 22);
        lyrCloseWrap.setBackground(pill(Color.parseColor("#24FFFFFF"), 99));
        ((IconView) lyrCloseWrap.getTag()).setIcon(IconView.CHEVRON_DOWN, Color.WHITE);
        lyrCloseWrap.setOnClickListener(v -> toggleLyricsPanel());
        lyrTopBar.addView(lyrCloseWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout lyrMetaCol = new LinearLayout(this);
        lyrMetaCol.setOrientation(LinearLayout.VERTICAL);
        lyrMetaCol.setPadding(dp(12), 0, dp(10), 0);
        lyricsTitleTv = new TextView(this);
        lyricsTitleTv.setTextColor(Color.WHITE);
        lyricsTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        lyricsTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        lyricsTitleTv.setSingleLine(true);
        lyricsTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        lyrMetaCol.addView(lyricsTitleTv);

        lyricsArtistTv = new TextView(this);
        lyricsArtistTv.setTextColor(Color.parseColor("#B8FFFFFF"));
        lyricsArtistTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        lyricsArtistTv.setSingleLine(true);
        lyricsArtistTv.setEllipsize(TextUtils.TruncateAt.END);
        lyrMetaCol.addView(lyricsArtistTv);
        lyrTopBar.addView(lyrMetaCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        lyricsSyncMinusBtn = makePillBtn("-0.2s", 7, 5, 10.5f);
        lyricsSyncMinusBtn.setTextColor(Color.WHITE);
        lyricsSyncMinusBtn.setBackground(pill(Color.parseColor("#22FFFFFF"), 99));
        lyricsSyncMinusBtn.setOnClickListener(v -> adjustLyricOffset(-200));
        lyrTopBar.addView(lyricsSyncMinusBtn);

        lyricsModeBadge = makePillBtn("Letra", 9, 5, 10.5f);
        lyricsModeBadge.setTextColor(Color.WHITE);
        lyricsModeBadge.setBackground(pill(Color.parseColor("#28FFFFFF"), 99));
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mbLp.setMargins(dp(4), 0, dp(4), 0);
        lyricsModeBadge.setOnClickListener(v -> {
            if (lyricsSynced && currentLyricOffsetMs != 0) {
                adjustLyricOffset(-currentLyricOffsetMs);
            }
        });
        lyrTopBar.addView(lyricsModeBadge, mbLp);

        lyricsSyncPlusBtn = makePillBtn("+0.2s", 7, 5, 10.5f);
        lyricsSyncPlusBtn.setTextColor(Color.WHITE);
        lyricsSyncPlusBtn.setBackground(pill(Color.parseColor("#22FFFFFF"), 99));
        lyricsSyncPlusBtn.setOnClickListener(v -> adjustLyricOffset(200));
        lyrTopBar.addView(lyricsSyncPlusBtn);
        lyricsPanel.addView(lyrTopBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));



        lyricsScroll = new ScrollView(this);
        lyricsScroll.setVerticalScrollBarEnabled(false);
        lyricsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        lyricsScroll.setOnTouchListener((v, ev) -> {
            lastUserLyricTouchMs = System.currentTimeMillis();
            return false;
        });

        lyricsLinesBox = new LinearLayout(this);
        lyricsLinesBox.setOrientation(LinearLayout.VERTICAL);
        lyricsLinesBox.setPadding(dp(4), dp(72), dp(4), dp(120));

        lyricsBodyTv = new TextView(this);
        lyricsBodyTv.setTextColor(Color.parseColor("#E6FFFFFF"));
        lyricsBodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        lyricsBodyTv.setTypeface(Typeface.DEFAULT_BOLD);
        lyricsBodyTv.setLineSpacing(dp(8), 1.08f);
        lyricsBodyTv.setText("Buscando letra...");
        lyricsLinesBox.addView(lyricsBodyTv);

        lyricsScroll.addView(lyricsLinesBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lsLp.setMargins(0, dp(10), 0, dp(10));
        lyricsPanel.addView(lyricsScroll, lsLp);

        FrameLayout lyrProgTrack = new FrameLayout(this);
        lyrProgTrack.setBackground(pill(Color.parseColor("#33FFFFFF"), 99));
        lyricsProgFill = new View(this);
        lyricsProgFill.setBackground(pill(Color.WHITE, 99));
        lyrProgTrack.addView(lyricsProgFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        lyricsPanel.addView(lyrProgTrack, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        LinearLayout lyrBottomBar = new LinearLayout(this);
        lyrBottomBar.setOrientation(LinearLayout.HORIZONTAL);
        lyrBottomBar.setGravity(Gravity.CENTER_VERTICAL);
        lyrBottomBar.setPadding(0, dp(10), 0, 0);

        lyricsCurTimeTv = new TextView(this);
        lyricsCurTimeTv.setTextColor(Color.parseColor("#B8FFFFFF"));
        lyricsCurTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lyricsCurTimeTv.setText("0:00");
        lyrBottomBar.addView(lyricsCurTimeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        lyricsPlayWrap = makeIconCircle(IconView.PLAY, 24);
        lyricsPlayIcon = (IconView) lyricsPlayWrap.getTag();
        lyricsPlayWrap.setBackground(pill(Color.WHITE, 99));
        lyricsPlayIcon.setIcon(IconView.PLAY, Color.parseColor("#141218"));
        lyricsPlayWrap.setOnClickListener(v -> {
            togglePlayPause();
            syncLyricsPlayButton();
        });
        lyrBottomBar.addView(lyricsPlayWrap, new LinearLayout.LayoutParams(dp(50), dp(50)));

        lyricsTotTimeTv = new TextView(this);
        lyricsTotTimeTv.setTextColor(Color.parseColor("#B8FFFFFF"));
        lyricsTotTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lyricsTotTimeTv.setGravity(Gravity.END);
        lyricsTotTimeTv.setText("0:00");
        lyrBottomBar.addView(lyricsTotTimeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lyricsPanel.addView(lyrBottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(lyricsPanel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mp4LibraryView = new LinearLayout(this);
        mp4LibraryView.setOrientation(LinearLayout.VERTICAL);
        mp4LibraryView.setPadding(dp(14), dp(14), dp(14), dp(24));
        mp4LibraryView.setVisibility(View.GONE);
        mp4LibraryView.setClickable(true);

        LinearLayout mp4TopRow = new LinearLayout(this);
        mp4TopRow.setOrientation(LinearLayout.HORIZONTAL);
        mp4TopRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout mp4BackWrap = makeIconCircle(IconView.BACK, 20);
        mp4BackWrap.setOnClickListener(v -> closeMp4Library());
        mp4TopRow.addView(mp4BackWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView mp4Heading = new TextView(this);
        mp4Heading.setText("Videos MP4");
        mp4Heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        mp4Heading.setTypeface(Typeface.DEFAULT_BOLD);
        mp4Heading.setPadding(dp(12), 0, dp(8), 0);
        mp4TopRow.addView(mp4Heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pickMp4Btn = makePillBtn("Elegir MP4", 12, 7, 11.5f);
        pickMp4Btn.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("video/*");
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/mp4", "video/x-matroska", "video/webm", "video/*"});
            try {
                startActivityForResult(pick, REQ_PICK_MP4);
            } catch (Exception ignored) {}
        });
        mp4TopRow.addView(pickMp4Btn);
        mp4LibraryView.addView(mp4TopRow);

        ScrollView mp4Scroll = new ScrollView(this);
        mp4ListBox = new LinearLayout(this);
        mp4ListBox.setOrientation(LinearLayout.VERTICAL);
        mp4ListBox.setPadding(0, dp(12), 0, dp(24));
        mp4Scroll.addView(mp4ListBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams mp4SLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mp4SLp.setMargins(0, dp(10), 0, 0);
        mp4LibraryView.addView(mp4Scroll, mp4SLp);
        root.addView(mp4LibraryView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        videoPlayerOverlay = new FrameLayout(this);
        videoPlayerOverlay.setBackgroundColor(Color.BLACK);
        videoPlayerOverlay.setVisibility(View.GONE);
        videoPlayerOverlay.setClickable(true);

        videoView = new VideoView(this);
        videoPlayerOverlay.addView(videoView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        videoPlayerOverlay.setOnClickListener(v -> {
            videoControlsVisible = !videoControlsVisible;
            int vis = videoControlsVisible ? View.VISIBLE : View.GONE;
            if (videoHudTop != null) videoHudTop.setVisibility(vis);
            if (videoHudBottom != null) videoHudBottom.setVisibility(vis);
        });

        videoHudTop = new LinearLayout(this);
        videoHudTop.setOrientation(LinearLayout.HORIZONTAL);
        videoHudTop.setGravity(Gravity.CENTER_VERTICAL);
        videoHudTop.setPadding(dp(14), dp(14), dp(14), dp(14));
        videoHudTop.setBackgroundColor(Color.parseColor("#88000000"));
        FrameLayout vidClose = makeIconCircle(IconView.BACK, 20);
        vidClose.setBackground(pill(Color.parseColor("#33FFFFFF"), 99));
        ((IconView) vidClose.getTag()).setIcon(IconView.BACK, Color.WHITE);
        vidClose.setOnClickListener(v -> closeVideoPlayer());
        videoHudTop.addView(vidClose, new LinearLayout.LayoutParams(dp(40), dp(40)));

        videoTitleTv = new TextView(this);
        videoTitleTv.setTextColor(Color.WHITE);
        videoTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        videoTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        videoTitleTv.setSingleLine(true);
        videoTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        videoTitleTv.setPadding(dp(12), 0, dp(8), 0);
        videoHudTop.addView(videoTitleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        videoPlayerOverlay.addView(videoHudTop, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        videoHudBottom = new LinearLayout(this);
        videoHudBottom.setOrientation(LinearLayout.VERTICAL);
        videoHudBottom.setPadding(dp(18), dp(12), dp(18), dp(18));
        videoHudBottom.setBackgroundColor(Color.parseColor("#99000000"));

        FrameLayout vidProgTrack = new FrameLayout(this);
        View vidRail = new View(this);
        vidRail.setBackground(pill(Color.parseColor("#4AFFFFFF"), 99));
        vidProgTrack.addView(vidRail, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(6), Gravity.CENTER_VERTICAL));
        videoProgFill = new View(this);
        videoProgFill.setBackground(pill(Color.WHITE, 99));
        vidProgTrack.addView(videoProgFill, new FrameLayout.LayoutParams(0, dp(6), Gravity.CENTER_VERTICAL));
        videoProgThumb = new View(this);
        videoProgThumb.setBackground(pill(Color.WHITE, 99));
        vidProgTrack.addView(videoProgThumb, new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER_VERTICAL));
        vidProgTrack.setOnTouchListener((v, ev) -> {
            if (videoView == null) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE
                || act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                try {
                    int dur = Math.max(1, videoView.getDuration());
                    int w = Math.max(1, v.getWidth());
                    float frac = Math.max(0f, Math.min(1f, ev.getX() / (float) w));
                    int target = Math.round(dur * frac);
                    videoSeekTargetMs = target;
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        videoScrubbing = true;
                        renderVideoBarAt(target, dur);
                    } else {
                        videoScrubbing = false;
                        seekVideoExact(target, dur);
                    }
                } catch (Exception ignored) {
                    videoScrubbing = false;
                }
                return true;
            }
            return false;
        });
        videoHudBottom.addView(vidProgTrack, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        LinearLayout vidCtrlRow = new LinearLayout(this);
        vidCtrlRow.setOrientation(LinearLayout.HORIZONTAL);
        vidCtrlRow.setGravity(Gravity.CENTER_VERTICAL);
        vidCtrlRow.setPadding(0, dp(10), 0, 0);

        videoCurTimeTv = new TextView(this);
        videoCurTimeTv.setTextColor(Color.WHITE);
        videoCurTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        videoCurTimeTv.setText("0:00");
        vidCtrlRow.addView(videoCurTimeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView vidRew = makePillBtn("-10s", 10, 6, 11.5f);
        vidRew.setTextColor(Color.WHITE);
        vidRew.setBackground(pill(Color.parseColor("#33FFFFFF"), 99));
        vidRew.setOnClickListener(v -> {
            try {
                if (videoView != null) {
                    int dur = Math.max(1, videoView.getDuration());
                    int base = System.currentTimeMillis() < videoSeekHoldUntilMs ? videoSeekTargetMs : videoView.getCurrentPosition();
                    seekVideoExact(Math.max(0, base - 10000), dur);
                }
            } catch (Exception ignored) {}
        });
        vidCtrlRow.addView(vidRew);

        videoPlayBtn = makeIconCircle(IconView.PAUSE, 22);
        videoPlayIcon = (IconView) videoPlayBtn.getTag();
        videoPlayBtn.setBackground(pill(Color.WHITE, 99));
        videoPlayIcon.setIcon(IconView.PAUSE, Color.BLACK);
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        vpLp.setMargins(dp(12), 0, dp(12), 0);
        videoPlayBtn.setOnClickListener(v -> {
            try {
                if (videoView != null) {
                    if (videoView.isPlaying()) {
                        videoView.pause();
                        videoPlayIcon.setIcon(IconView.PLAY, Color.BLACK);
                    } else {
                        videoView.start();
                        videoPlayIcon.setIcon(IconView.PAUSE, Color.BLACK);
                    }
                }
            } catch (Exception ignored) {}
        });
        vidCtrlRow.addView(videoPlayBtn, vpLp);

        TextView vidFwd = makePillBtn("+10s", 10, 6, 11.5f);
        vidFwd.setTextColor(Color.WHITE);
        vidFwd.setBackground(pill(Color.parseColor("#33FFFFFF"), 99));
        vidFwd.setOnClickListener(v -> {
            try {
                if (videoView != null) {
                    int dur = Math.max(1, videoView.getDuration());
                    int base = System.currentTimeMillis() < videoSeekHoldUntilMs ? videoSeekTargetMs : videoView.getCurrentPosition();
                    seekVideoExact(Math.min(dur, base + 10000), dur);
                }
            } catch (Exception ignored) {}
        });
        vidCtrlRow.addView(vidFwd);

        videoSpeedBtn = makePillBtn("1×", 9, 6, 11.5f);
        videoSpeedBtn.setTextColor(Color.WHITE);
        videoSpeedBtn.setBackground(pill(Color.parseColor("#33FFFFFF"), 99));
        LinearLayout.LayoutParams vsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vsLp.setMargins(dp(8), 0, 0, 0);
        videoSpeedBtn.setOnClickListener(v -> {
            float[] opts = new float[]{0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
            int cur = 1;
            for (int i = 0; i < opts.length; i++) {
                if (Math.abs(opts[i] - videoSpeed) < 0.05f) {
                    cur = i;
                    break;
                }
            }
            videoSpeed = opts[(cur + 1) % opts.length];
            String lbl = (videoSpeed == Math.round(videoSpeed)) ? (Math.round(videoSpeed) + "×") : (videoSpeed + "×");
            videoSpeedBtn.setText(lbl);
            applyVideoPlaybackSpeed();
        });
        vidCtrlRow.addView(videoSpeedBtn, vsLp);

        videoTotTimeTv = new TextView(this);
        videoTotTimeTv.setTextColor(Color.WHITE);
        videoTotTimeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        videoTotTimeTv.setGravity(Gravity.END);
        videoTotTimeTv.setText("0:00");
        vidCtrlRow.addView(videoTotTimeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        videoHudBottom.addView(vidCtrlRow);
        videoPlayerOverlay.addView(videoHudBottom, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.addView(videoPlayerOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        onlineSearchView = new LinearLayout(this);
        onlineSearchView.setOrientation(LinearLayout.VERTICAL);
        onlineSearchView.setPadding(dp(14), dp(14), dp(14), dp(24));
        onlineSearchView.setVisibility(View.GONE);
        onlineSearchView.setClickable(true);

        LinearLayout betaTopRow = new LinearLayout(this);
        betaTopRow.setOrientation(LinearLayout.HORIZONTAL);
        betaTopRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout betaBackWrap = makeIconCircle(IconView.BACK, 20);
        betaBackWrap.setOnClickListener(v -> closeOnlineSearchBeta());
        betaTopRow.addView(betaBackWrap, new LinearLayout.LayoutParams(dp(40), dp(40)));

        TextView betaHeading = new TextView(this);
        betaHeading.setText("Buscar música online");
        betaHeading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        betaHeading.setTypeface(Typeface.DEFAULT_BOLD);
        betaHeading.setPadding(dp(12), 0, dp(8), 0);
        betaTopRow.addView(betaHeading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView betaPillTag = makePillBtn("BETA", 9, 4, 10f);
        betaTopRow.addView(betaPillTag);
        onlineSearchView.addView(betaTopRow);

        LinearLayout betaQueryRow = new LinearLayout(this);
        betaQueryRow.setOrientation(LinearLayout.HORIZONTAL);
        betaQueryRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bqrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bqrLp.setMargins(0, dp(12), 0, dp(8));

        onlineSearchInput = new EditText(this);
        onlineSearchInput.setHint("Canción o artista abierto (Audius)...");
        onlineSearchInput.setSingleLine(true);
        onlineSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        onlineSearchInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        betaQueryRow.addView(onlineSearchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView betaGoBtn = makePillBtn("Buscar", 14, 10, 12f);
        LinearLayout.LayoutParams bgbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bgbLp.setMargins(dp(8), 0, 0, 0);
        betaGoBtn.setOnClickListener(v -> runOnlineMusicSearch(onlineSearchInput.getText().toString().trim()));
        betaQueryRow.addView(betaGoBtn, bgbLp);
        onlineSearchView.addView(betaQueryRow, bqrLp);

        ScrollView betaScroll = new ScrollView(this);
        onlineResultsBox = new LinearLayout(this);
        onlineResultsBox.setOrientation(LinearLayout.VERTICAL);
        onlineResultsBox.setPadding(0, dp(6), 0, dp(24));
        betaScroll.addView(onlineResultsBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        onlineSearchView.addView(betaScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(onlineSearchView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawerBackdrop = new FrameLayout(this);
        drawerBackdrop.setBackgroundColor(Color.parseColor("#88000000"));
        drawerBackdrop.setVisibility(View.GONE);
        drawerBackdrop.setOnClickListener(v -> closeDrawerMenu());

        drawerPanel = new LinearLayout(this);
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setPadding(dp(18), dp(26), dp(18), dp(22));
        drawerPanel.setClickable(true);
        TextView drHeader = new TextView(this);
        drHeader.setText("Kyoto · Vinyl Edition");
        drHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        drHeader.setTypeface(Typeface.DEFAULT_BOLD);
        drawerPanel.addView(drHeader);

        TextView drSub = new TextView(this);
        drSub.setText("ligero, rápido y gratis");
        drSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        drSub.setAlpha(0.75f);
        LinearLayout.LayoutParams dsubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dsubLp.setMargins(0, dp(2), 0, dp(18));
        drawerPanel.addView(drSub, dsubLp);

        String[] drLabels = new String[]{
            "Canciones",
            "Favoritos",
            "Videos MP4",
            "Buscar música (BETA)",
            "Novedades · Vinyl Edition",
            "Ajustes"
        };
        int[] drIcons = new int[]{
            IconView.NOTE,
            IconView.HEART_FILLED,
            IconView.VIDEO,
            IconView.SEARCH,
            IconView.SPARK,
            IconView.GEAR
        };
        for (int i = 0; i < drLabels.length; i++) {
            final int idx = i;
            LinearLayout rowBtn = new LinearLayout(this);
            rowBtn.setOrientation(LinearLayout.HORIZONTAL);
            rowBtn.setGravity(Gravity.CENTER_VERTICAL);
            rowBtn.setPadding(dp(14), dp(12), dp(14), dp(12));
            IconView ic = new IconView(this, drIcons[i]);
            ic.setIcon(drIcons[i], palettes[themeIdx].primary);
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            icLp.setMargins(0, 0, dp(12), 0);
            rowBtn.addView(ic, icLp);
            TextView lbl = new TextView(this);
            lbl.setText(drLabels[i]);
            lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            lbl.setTypeface(Typeface.DEFAULT_BOLD);
            lbl.setTextColor(palettes[themeIdx].on);
            rowBtn.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams diLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            diLp.setMargins(0, 0, 0, dp(8));
            rowBtn.setOnClickListener(v -> {
                closeDrawerMenu();
                if (idx == 0) {
                    activeTab = 0;
                    filterTracks();
                    applyPalette();
                } else if (idx == 1) {
                    activeTab = 1;
                    filterTracks();
                    applyPalette();
                } else if (idx == 2) {
                    openMp4Library();
                } else if (idx == 3) {
                    openOnlineSearchBeta();
                } else if (idx == 4) {
                    showChangelogModal();
                } else if (idx == 5) {
                    openSettingsScreen();
                }
            });
            drawerPanel.addView(rowBtn, diLp);
        }
        drawerBackdrop.addView(drawerPanel, new FrameLayout.LayoutParams(dp(268), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
        root.addView(drawerBackdrop, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        changelogOverlay = new FrameLayout(this);
        changelogOverlay.setBackgroundColor(Color.parseColor("#99000000"));
        changelogOverlay.setVisibility(View.GONE);
        changelogOverlay.setOnClickListener(v -> closeChangelogModal());
        changelogCard = new LinearLayout(this);
        changelogCard.setOrientation(LinearLayout.VERTICAL);
        changelogCard.setPadding(dp(22), dp(22), dp(22), dp(20));
        changelogCard.setClickable(true);
        TextView clTitle = new TextView(this);
        clTitle.setText("Novedades · Vinyl Edition");
        clTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        clTitle.setTypeface(Typeface.DEFAULT_BOLD);
        changelogCard.addView(clTitle);

        TextView clBody = new TextView(this);
        clBody.setText(
            "• Sincronización vocal por sílabas con ajuste fino de ±0.2s por canción.\n"
            + "• Personalización extra: tamaño y alineación de letras + forma de carátula.\n"
            + "• Menú lateral con 3 barritas (≡), icono geométrico y nueva pantalla de carga.\n"
            + "• Descargas en Buscar BETA vía MediaStore (Android 10–15) y modo MP4 sin saltos.\n"
            + "• Nota musical (♫) animada independiente dentro de la letra sincronizada."
        );
        clBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        clBody.setLineSpacing(dp(5), 1.08f);
        LinearLayout.LayoutParams clbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clbLp.setMargins(0, dp(12), 0, dp(18));
        changelogCard.addView(clBody, clbLp);

        TextView clOk = makePillBtn("Entendido", 16, 10, 13f);
        clOk.setOnClickListener(v -> closeChangelogModal());
        changelogCard.addView(clOk, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams ccLp = new FrameLayout.LayoutParams(dp(316), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        changelogOverlay.addView(changelogCard, ccLp);
        root.addView(changelogOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        splashOverlay = new FrameLayout(this);
        int spTop = blendColor(Color.parseColor("#111018"), palettes[themeIdx].primary, 0.24f);
        int spBot = Color.parseColor("#0B0A0F");
        splashOverlay.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{spTop, spBot}));
        LinearLayout splashInner = new LinearLayout(this);
        splashInner.setOrientation(LinearLayout.VERTICAL);
        splashInner.setGravity(Gravity.CENTER);

        ImageView splashIcon = new ImageView(this);
        try {
            Drawable appIcon = getPackageManager().getApplicationIcon(getPackageName());
            splashIcon.setImageDrawable(appIcon);
        } catch (Exception ignored) {}
        splashIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        splashIcon.setClipToOutline(true);
        splashIcon.setBackground(pill(Color.parseColor("#121118"), 28));
        splashInner.addView(splashIcon, new LinearLayout.LayoutParams(dp(104), dp(104)));

        TextView splashName = new TextView(this);
        splashName.setText("Kyoto");
        splashName.setTextColor(Color.WHITE);
        splashName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f);
        splashName.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams snLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        snLp.setMargins(0, dp(16), 0, 0);
        splashInner.addView(splashName, snLp);

        TextView splashTagline = new TextView(this);
        splashTagline.setText("ligero, rápido y gratis");
        splashTagline.setTextColor(Color.parseColor("#C8FFFFFF"));
        splashTagline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.setMargins(0, dp(5), 0, dp(22));
        splashInner.addView(splashTagline, stLp);

        FrameLayout loadTrack = new FrameLayout(this);
        loadTrack.setBackground(pill(Color.parseColor("#28FFFFFF"), 99));
        View loadBar = new View(this);
        loadBar.setBackground(pill(palettes[themeIdx].primary, 99));
        loadTrack.addView(loadBar, new FrameLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.MATCH_PARENT));
        splashInner.addView(loadTrack, new LinearLayout.LayoutParams(dp(132), dp(4)));
        loadBar.animate().translationX(dp(86)).setDuration(1250).setInterpolator(new DecelerateInterpolator()).start();

        splashOverlay.addView(splashInner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(splashOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (!"Vinyl Edition".equals(prefs.getString("seen_changelog_ver", ""))) {
            ui.postDelayed(this::showChangelogModal, 1720);
        }

        splashInner.setScaleX(0.84f);
        splashInner.setScaleY(0.84f);
        splashInner.setAlpha(0f);
        splashInner.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(300).setInterpolator(new OvershootInterpolator(1.05f)).start();
        ui.postDelayed(() -> {
            if (splashOverlay != null) {
                splashOverlay.animate()
                    .alpha(0f)
                    .scaleX(1.05f)
                    .scaleY(1.05f)
                    .setDuration(260)
                    .withEndAction(() -> splashOverlay.setVisibility(View.GONE))
                    .start();
            }
        }, 1450);

        tabAll.setOnClickListener(v -> { activeTab = 0; filterTracks(); applyPalette(); });
        tabFavs.setOnClickListener(v -> { activeTab = 1; filterTracks(); applyPalette(); });
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            public void onTextChanged(CharSequence s, int st, int b, int c) { query = s.toString().toLowerCase(Locale.US).trim(); filterTracks(); }
            public void afterTextChanged(Editable e) {}
        });
        listView.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < shownTracks.size()) {
                playTrack(shownTracks.get(pos), false);
            }
        });
        playWrap.setOnClickListener(v -> togglePlayPause());
        rewWrap.setOnClickListener(v -> seekDelta(-10000));
        fwdWrap.setOnClickListener(v -> seekDelta(10000));
        prevWrap.setOnClickListener(v -> skipTrack(-1));
        nextWrap.setOnClickListener(v -> skipTrack(1));
        shuffleWrap.setOnClickListener(v -> { shuffle = !shuffle; applyPalette(); });
        repeatWrap.setOnClickListener(v -> { repeat = !repeat; if (mp != null) mp.setLooping(repeat); applyPalette(); });
        speedBtn.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % speeds.length;
            speedBtn.setText(speeds[speedIdx] + "×");
            applyPlaybackSpeed();
        });
        waveSeek.setListener(new WaveSeekBar.Listener() {
            public void onStartScrub() { scrubbing = true; }
            public void onScrub(int progress) { curTimeTv.setText(fmt(progress)); }
            public void onStopScrub(int progress) {
                scrubbing = false;
                if (mp != null) mp.seekTo(progress);
            }
        });
    }

    private TextView makeSectionHeader(String label, int topMarginDp, Palette p) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(p.primary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(topMarginDp), 0, dp(8));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void openSettingsScreen() {
        rebuildSettingsContent();
        settingsView.setVisibility(View.VISIBLE);
        libraryView.setVisibility(View.GONE);
        miniBar.setVisibility(View.GONE);
        playerView.setVisibility(View.GONE);
    }

    private void closeSettingsScreen() {
        settingsView.setVisibility(View.GONE);
        libraryView.setVisibility(View.VISIBLE);
        if (currentTrack != null) miniBar.setVisibility(View.VISIBLE);
    }

    private void rebuildSettingsContent() {
        settingsContent.removeAllViews();
        Palette p = palettes[themeIdx];
        int cardFill = customBgBitmap != null ? withAlpha(p.s2, 224) : p.s2;

        // Zona 1: Idioma
        LinearLayout zLang = makeSettingsZone(p);
        zLang.addView(makeSectionHeader(tr("Idioma / Language", "Language / Idioma"), 0, p));
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] lgCodes = new String[]{"es", "en"};
        String[] lgNames = new String[]{"Español", "English"};
        for (int i = 0; i < 2; i++) {
            final String code = lgCodes[i];
            TextView b = makePillBtn(lgNames[i], 10, 9, 12f);
            boolean on = code.equals(appLang);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i == 0) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                appLang = code;
                PlaybackService.englishUi = "en".equals(code);
                prefs.edit().putString("app_lang", code).apply();
                applyLanguageLabels();
                applyPalette();
                rebuildSettingsContent();
                pushMediaNotification();
            });
            langRow.addView(b, blp);
        }
        zLang.addView(langRow);
        settingsContent.addView(zLang);

        // Zona 2: Apariencia, Material You y Liquid Glass (BETA)
        LinearLayout zApp = makeSettingsZone(p);
        zApp.addView(makeSectionHeader(tr("Apariencia y estilo", "Appearance & style"), 0, p));
        LinearLayout appModeRow = new LinearLayout(this);
        appModeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] amLabels = new String[]{tr("Tema elegido", "Selected"), "Material You", tr("Oscuro puro", "Pure dark")};
        for (int i = 0; i < amLabels.length; i++) {
            final int mode = i;
            TextView b = makePillBtn(amLabels[i], 8, 9, 11f);
            boolean on = (appearanceMode == mode);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < amLabels.length - 1) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                appearanceMode = mode;
                prefs.edit().putInt("appearance_mode", mode).apply();
                syncSystemPaletteIfNeeded();
                applyPalette();
                rebuildSettingsContent();
            });
            appModeRow.addView(b, blp);
        }
        zApp.addView(appModeRow);
        TextView glassBtn = makePillBtn(
            liquidGlassBeta
                ? tr("Liquid Glass (BETA) · Activado", "Liquid Glass (BETA) · On")
                : tr("Liquid Glass (BETA) · Desactivado", "Liquid Glass (BETA) · Off"),
            12, 10, 11.5f
        );
        glassBtn.setTextColor(liquidGlassBeta ? p.onPrimary : p.on);
        glassBtn.setBackground(liquidGlassBeta ? glassSurface(p.primary, 14) : pill(cardFill, 14));
        LinearLayout.LayoutParams glLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glLp.setMargins(0, dp(8), 0, 0);
        glassBtn.setOnClickListener(v -> {
            liquidGlassBeta = !liquidGlassBeta;
            prefs.edit().putBoolean("liquid_glass_beta", liquidGlassBeta).apply();
            applyPalette();
            rebuildSettingsContent();
        });
        zApp.addView(glassBtn, glLp);
        settingsContent.addView(zApp);

        // Zona 3: Forma de portada
        LinearLayout zCover = makeSettingsZone(p);
        zCover.addView(makeSectionHeader(tr("Forma de portada", "Cover shape"), 0, p));
        LinearLayout shapeRow = new LinearLayout(this);
        shapeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] shLabels = new String[]{tr("Curva", "Rounded"), tr("Suave", "Soft"), tr("Circular", "Circle"), tr("Vinilo", "Vinyl")};
        for (int i = 0; i < shLabels.length; i++) {
            final int mode = i;
            TextView b = makePillBtn(shLabels[i], 8, 9, 11.5f);
            boolean on = (artCornerMode == mode);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < shLabels.length - 1) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                artCornerMode = mode;
                prefs.edit().putInt("art_corner_mode", mode).apply();
                applyCoverCornerOutline();
                applyPalette();
                rebuildSettingsContent();
            });
            shapeRow.addView(b, blp);
        }
        zCover.addView(shapeRow);
        settingsContent.addView(zCover);

        // Zona 3b: Estilo de biblioteca (Moderna / Clásica)
        LinearLayout zLib = makeSettingsZone(p);
        zLib.addView(makeSectionHeader(tr("Lista de canciones", "Song list style"), 0, p));
        LinearLayout libStyleRow = new LinearLayout(this);
        libStyleRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] lsLabels = new String[]{tr("Moderna", "Modern"), tr("Clásica", "Classic")};
        for (int i = 0; i < 2; i++) {
            final boolean isMod = (i == 0);
            TextView b = makePillBtn(lsLabels[i], 10, 9, 11.5f);
            boolean on = (libraryStyleModern == isMod);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i == 0) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                libraryStyleModern = isMod;
                prefs.edit().putBoolean("library_style_modern", isMod).apply();
                if (adapter != null) adapter.notifyDataSetChanged();
                rebuildSettingsContent();
            });
            libStyleRow.addView(b, blp);
        }
        zLib.addView(libStyleRow);
        settingsContent.addView(zLib);

        // Zona 4: Letras
        LinearLayout zLyrics = makeSettingsZone(p);
        zLyrics.addView(makeSectionHeader(tr("Letras", "Lyrics"), 0, p));
        LinearLayout lyrSizeRow = new LinearLayout(this);
        lyrSizeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] szLabels = new String[]{tr("Pequeña", "Small"), tr("Normal", "Normal"), tr("Grande", "Large")};
        for (int i = 0; i < szLabels.length; i++) {
            final int mode = i;
            TextView b = makePillBtn(szLabels[i], 8, 9, 11.5f);
            boolean on = (lyricSizeMode == mode);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < szLabels.length - 1) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                lyricSizeMode = mode;
                prefs.edit().putInt("lyric_size_mode", mode).apply();
                rebuildSettingsContent();
            });
            lyrSizeRow.addView(b, blp);
        }
        zLyrics.addView(lyrSizeRow);

        LinearLayout alignRow = new LinearLayout(this);
        alignRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.setMargins(0, dp(8), 0, 0);
        String[] alLabels = new String[]{tr("Izquierda", "Align left"), tr("Centradas", "Centered")};
        for (int i = 0; i < 2; i++) {
            final boolean center = (i == 1);
            TextView b = makePillBtn(alLabels[i], 10, 9, 11.5f);
            boolean on = (lyricAlignCenter == center);
            b.setTextColor(on ? p.onPrimary : p.on);
            b.setBackground(pill(on ? p.primary : cardFill, 14));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i == 0) blp.setMargins(0, 0, dp(6), 0);
            b.setOnClickListener(v -> {
                lyricAlignCenter = center;
                prefs.edit().putBoolean("lyric_align_center", center).apply();
                rebuildSettingsContent();
            });
            alignRow.addView(b, blp);
        }
        zLyrics.addView(alignRow, arLp);
        TextView qlBtn = makePillBtn(
            quickLyricsEnabled
                ? tr("Letra de acceso rápido · Activada", "Quick-access lyrics · On")
                : tr("Letra de acceso rápido · Desactivada", "Quick-access lyrics · Off"),
            10, 9, 11.5f
        );
        qlBtn.setTextColor(quickLyricsEnabled ? p.onPrimary : p.on);
        qlBtn.setBackground(pill(quickLyricsEnabled ? p.primary : cardFill, 14));
        LinearLayout.LayoutParams qlbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlbLp.setMargins(0, dp(8), 0, 0);
        qlBtn.setOnClickListener(v -> {
            quickLyricsEnabled = !quickLyricsEnabled;
            prefs.edit().putBoolean("quick_lyrics_inline", quickLyricsEnabled).apply();
            if (quickLyricsBox != null) quickLyricsBox.setVisibility(quickLyricsEnabled ? View.VISIBLE : View.GONE);
            rebuildSettingsContent();
        });
        zLyrics.addView(qlBtn, qlbLp);
        settingsContent.addView(zLyrics);

        settingsContent.addView(makeSectionHeader("Tema de color", 0, p));

        for (int r = 0; r < palettes.length; r += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2 && r + c < palettes.length; c++) {
                final int idx = r + c;
                Palette opt = palettes[idx];
                boolean selected = (idx == themeIdx);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(12), dp(11), dp(12), dp(11));
                card.setBackground(selected
                    ? outlinedPill(withAlpha(p.container, customBgBitmap != null ? 235 : 255), p.primary, 2, 18)
                    : pill(cardFill, 18));

                View dot = new View(this);
                dot.setBackground(pill(opt.primary, 99));
                card.addView(dot, new LinearLayout.LayoutParams(dp(18), dp(18)));

                View dot2 = new View(this);
                dot2.setBackground(pill(opt.tertiary, 99));
                LinearLayout.LayoutParams d2Lp = new LinearLayout.LayoutParams(dp(10), dp(10));
                d2Lp.setMargins(dp(-4), dp(8), 0, 0);
                card.addView(dot2, d2Lp);

                TextView nameTv = new TextView(this);
                nameTv.setText(opt.name);
                nameTv.setTextColor(selected ? p.on : p.muted);
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                nameTv.setTypeface(Typeface.DEFAULT_BOLD);
                nameTv.setPadding(dp(9), 0, 0, 0);
                card.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                card.setOnClickListener(v -> {
                    themeIdx = idx;
                    prefs.edit().putInt("theme", idx).apply();
                    applyPalette();
                    rebuildSettingsContent();
                });

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cLp.setMargins(c == 0 ? 0 : dp(5), 0, c == 0 ? dp(5) : 0, dp(9));
                row.addView(card, cLp);
            }
            settingsContent.addView(row);
        }

        settingsContent.addView(makeSectionHeader("Fondo personalizado", 12, p));
        LinearLayout bgBtns = new LinearLayout(this);
        bgBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView pickBgBtn = makePillBtn(customBgBitmap != null ? "Cambiar imagen" : "Elegir imagen", 14, 10, 12);
        pickBgBtn.setBackground(pill(p.primary, 99));
        pickBgBtn.setTextColor(p.onPrimary);
        pickBgBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_BG);
        });
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pbLp.setMargins(0, 0, customBgBitmap != null ? dp(6) : 0, 0);
        bgBtns.addView(pickBgBtn, pbLp);

        if (customBgBitmap != null) {
            TextView clearBgBtn = makePillBtn("Quitar fondo", 14, 10, 12);
            clearBgBtn.setBackground(pill(cardFill, 99));
            clearBgBtn.setTextColor(p.on);
            clearBgBtn.setOnClickListener(v -> {
                File f = customBgFile();
                if (f.exists()) f.delete();
                loadSavedCustomBackground();
                applyPalette();
                rebuildSettingsContent();
            });
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cbLp.setMargins(dp(6), 0, 0, 0);
            bgBtns.addView(clearBgBtn, cbLp);
        }
        settingsContent.addView(bgBtns);

        if (customBgBitmap != null) {
            LinearLayout dimRow = new LinearLayout(this);
            dimRow.setOrientation(LinearLayout.HORIZONTAL);
            int[] dimVals = new int[]{45, 65, 82};
            String[] dimLabels = new String[]{"Suave 45%", "Medio 65%", "Alto 82%"};
            for (int i = 0; i < dimVals.length; i++) {
                final int dv = dimVals[i];
                boolean active = (bgDimPct == dv);
                TextView chip = makePillBtn(dimLabels[i], 10, 8, 11.5f);
                chip.setBackground(pill(active ? p.container : cardFill, 99));
                chip.setTextColor(active ? p.primary : p.muted);
                chip.setOnClickListener(v -> {
                    bgDimPct = dv;
                    prefs.edit().putInt("bg_dim", dv).apply();
                    applyPalette();
                    rebuildSettingsContent();
                });
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                dlp.setMargins(i == 0 ? 0 : dp(4), dp(8), i == 2 ? 0 : dp(4), 0);
                dimRow.addView(chip, dlp);
            }
            settingsContent.addView(dimRow);
        }

        settingsContent.addView(makeSectionHeader("Reproducción y experiencia", 16, p));

        LinearLayout fadeRow = makeToggleRow(
            "Fundido al pausar",
            "Suaviza el volumen al pausar y reanudar",
            smoothFade ? "Activo" : "Off",
            smoothFade,
            p,
            cardFill
        );
        fadeRow.setOnClickListener(v -> {
            smoothFade = !smoothFade;
            prefs.edit().putBoolean("smooth_fade", smoothFade).apply();
            rebuildSettingsContent();
        });
        settingsContent.addView(fadeRow);

        LinearLayout onlineRow = makeToggleRow(
            "Carátulas HD y letras online",
            "Busca solo si hay internet; funciona offline igual",
            autoOnlineMeta ? "Activo" : "Off",
            autoOnlineMeta,
            p,
            cardFill
        );
        onlineRow.setOnClickListener(v -> {
            autoOnlineMeta = !autoOnlineMeta;
            prefs.edit().putBoolean("auto_online", autoOnlineMeta).apply();
            rebuildSettingsContent();
        });
        settingsContent.addView(onlineRow);

        LinearLayout waveRow = makeToggleRow(
            "Estilo de onda",
            "Amplitud y ritmo de la barra de progreso",
            livelyWave ? "Viva" : "Suave",
            livelyWave,
            p,
            cardFill
        );
        waveRow.setOnClickListener(v -> {
            livelyWave = !livelyWave;
            waveSeek.setLively(livelyWave);
            prefs.edit().putBoolean("lively_wave", livelyWave).apply();
            rebuildSettingsContent();
        });
        settingsContent.addView(waveRow);

        String sleepTitle = "Temporizador de apagado";
        if (sleepEndMs > System.currentTimeMillis()) {
            long remMin = Math.max(1L, (sleepEndMs - System.currentTimeMillis() + 59999L) / 60000L);
            sleepTitle = "Temporizador (" + remMin + " min)";
        }
        settingsContent.addView(makeSectionHeader(sleepTitle, 14, p));
        LinearLayout sleepRow = new LinearLayout(this);
        sleepRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] mins = new int[]{0, 15, 30, 45, 60};
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            boolean selectedSleep = (sleepEndMs <= System.currentTimeMillis()) ? (m == 0) : (m == activeSleepMins);
            TextView pillTv = makePillBtn(m == 0 ? "Off" : m + "m", 8, 8, 11.5f);
            pillTv.setBackground(pill(selectedSleep ? p.container : cardFill, 99));
            pillTv.setTextColor(selectedSleep ? p.primary : p.muted);
            pillTv.setOnClickListener(v -> {
                activeSleepMins = m;
                sleepEndMs = (m == 0) ? 0L : System.currentTimeMillis() + m * 60000L;
                rebuildSettingsContent();
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            slp.setMargins(i == 0 ? 0 : dp(3), 0, i == mins.length - 1 ? 0 : dp(3), 0);
            sleepRow.addView(pillTv, slp);
        }
        settingsContent.addView(sleepRow);

        settingsContent.addView(makeSectionHeader("Carpetas de música", 16, p));

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView addFolderBtn = makePillBtn("+ Buscar carpeta", 14, 10, 12);
        addFolderBtn.setBackground(pill(p.primary, 99));
        addFolderBtn.setTextColor(p.onPrimary);
        addFolderBtn.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_FOLDER);
        });
        LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        afLp.setMargins(0, 0, dp(6), 0);
        actionRow.addView(addFolderBtn, afLp);

        TextView rescanBtn = makePillBtn("Reescanear", 14, 10, 12);
        rescanBtn.setBackground(pill(cardFill, 99));
        rescanBtn.setTextColor(p.on);
        rescanBtn.setOnClickListener(v -> {
            noArtIds.clear();
            thumbCache.clear();
            fullArtCache.clear();
            loadDeviceMusic();
        });
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rsLp.setMargins(dp(6), 0, 0, 0);
        actionRow.addView(rescanBtn, rsLp);
        settingsContent.addView(actionRow);

        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> labels = new HashMap<>();
        for (Track t : allTracks) {
            counts.put(t.folderKey, counts.getOrDefault(t.folderKey, 0) + 1);
            labels.put(t.folderKey, t.folderLabel);
        }
        for (String tree : extraTrees) {
            String key = "tree:" + tree;
            if (!counts.containsKey(key)) {
                counts.put(key, 0);
                labels.put(key, friendlyTreeLabel(tree));
            }
        }

        List<String> keys = new ArrayList<>(counts.keySet());
        Collections.sort(keys, (a, b) -> labels.get(a).compareToIgnoreCase(labels.get(b)));

        if (keys.isEmpty()) {
            TextView emptyTv = new TextView(this);
            emptyTv.setText("No se encontraron carpetas todavía. Pulsa «+ Buscar carpeta» para elegir una.");
            emptyTv.setTextColor(p.muted);
            emptyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            emptyTv.setPadding(dp(4), dp(14), dp(4), dp(8));
            settingsContent.addView(emptyTv);
        } else {
            for (String key : keys) {
                boolean enabled = !hiddenFolders.contains(key);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(10), dp(12), dp(10));
                row.setBackground(pill(cardFill, 18));

                FrameLayout iconWrap = makeIconCircle(IconView.FOLDER, 18);
                ((IconView) iconWrap.getTag()).setIcon(IconView.FOLDER, enabled ? p.primary : p.muted);
                row.addView(iconWrap, new LinearLayout.LayoutParams(dp(34), dp(34)));

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setPadding(dp(8), 0, dp(8), 0);
                TextView fName = new TextView(this);
                fName.setText(labels.get(key));
                fName.setSingleLine(true);
                fName.setEllipsize(TextUtils.TruncateAt.END);
                fName.setTextColor(enabled ? p.on : p.muted);
                fName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                fName.setTypeface(Typeface.DEFAULT_BOLD);

                int n = counts.get(key);
                TextView fSub = new TextView(this);
                fSub.setText(n == 1 ? "1 canción" : n + " canciones");
                fSub.setTextColor(p.muted);
                fSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                info.addView(fName);
                info.addView(fSub);
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView badge = makePillBtn(enabled ? "Activa" : "Oculta", 12, 6, 11);
                badge.setBackground(pill(enabled ? p.container : p.s3, 99));
                badge.setTextColor(enabled ? p.primary : p.muted);
                row.addView(badge);

                row.setOnClickListener(v -> {
                    if (hiddenFolders.contains(key)) hiddenFolders.remove(key);
                    else hiddenFolders.add(key);
                    prefs.edit().putStringSet("hidden_folders", new HashSet<>(hiddenFolders)).apply();
                    filterTracks();
                    rebuildSettingsContent();
                });

                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.setMargins(0, dp(9), 0, 0);
                settingsContent.addView(row, rLp);
            }
        }

        TextView clearCacheBtn = makePillBtn("Limpiar caché de portadas extraídas", 14, 10, 12);
        clearCacheBtn.setBackground(pill(cardFill, 99));
        clearCacheBtn.setTextColor(p.muted);
        clearCacheBtn.setOnClickListener(v -> {
            File dir = rustCoverDir();
            File[] children = dir.listFiles();
            if (children != null) {
                for (File f : children) f.delete();
            }
            noArtIds.clear();
            thumbCache.clear();
            fullArtCache.clear();
            if (currentTrack != null) {
                bindArt(currentTrack, bigArt, bigArtLetter, true);
                bindMiniDisc(currentTrack);
            }
            adapter.notifyDataSetChanged();
        });
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ccLp.setMargins(0, dp(16), 0, 0);
        settingsContent.addView(clearCacheBtn, ccLp);

        TextView foot = new TextView(this);
        foot.setText(rustReady ? "Onda 9.0 · Núcleo nativo Rust activo" : "Onda 9.0 · Modo respaldo nativo");
        foot.setTextColor(p.muted);
        foot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.setMargins(0, dp(18), 0, 0);
        settingsContent.addView(foot, fLp);
    }

    private LinearLayout makeToggleRow(String title, String subtitle, String pillText, boolean active, Palette p, int cardFill) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(pill(cardFill, 18));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(p.on);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        TextView s = new TextView(this);
        s.setText(subtitle);
        s.setTextColor(p.muted);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        texts.addView(t);
        texts.addView(s);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = makePillBtn(pillText, 12, 6, 11);
        badge.setBackground(pill(active ? p.container : p.s3, 99));
        badge.setTextColor(active ? p.primary : p.muted);
        row.addView(badge);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(9));
        row.setLayoutParams(lp);
        return row;
    }

    private String friendlyTreeLabel(String treeUriStr) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(Uri.parse(treeUriStr));
            int colon = docId.indexOf(':');
            if (colon >= 0 && colon + 1 < docId.length()) {
                return docId.substring(colon + 1);
            }
            return docId;
        } catch (Exception e) {
            return "Carpeta añadida";
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_MP4 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri vUri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(vUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            String vName = "Video MP4";
            try (Cursor c = getContentResolver().query(vUri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String n = c.getString(0);
                    if (n != null && !n.trim().isEmpty()) vName = n.trim();
                }
            } catch (Exception ignored) {}
            playMp4Video(vUri, vName);
            return;
        }
        if (requestCode == REQ_PICK_BG && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri picked = data.getData();
            artPool.execute(() -> {
                try (InputStream is = getContentResolver().openInputStream(picked)) {
                    Bitmap raw = BitmapFactory.decodeStream(is);
                    if (raw != null) {
                        int maxDim = 1600;
                        float scale = Math.min(1f, (float) maxDim / Math.max(raw.getWidth(), raw.getHeight()));
                        Bitmap hd = scale < 1f
                            ? Bitmap.createScaledBitmap(raw, Math.round(raw.getWidth() * scale), Math.round(raw.getHeight() * scale), true)
                            : raw;
                        try (FileOutputStream out = new FileOutputStream(customBgFile())) {
                            hd.compress(Bitmap.CompressFormat.JPEG, 90, out);
                        }
                        ui.post(() -> {
                            loadSavedCustomBackground();
                            applyPalette();
                            if (settingsView.getVisibility() == View.VISIBLE) {
                                rebuildSettingsContent();
                            }
                        });
                    }
                } catch (Exception ignored) {}
            });
            return;
        }
        if (requestCode == REQ_PICK_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
            extraTrees.add(tree.toString());
            hiddenFolders.remove("tree:" + tree.toString());
            prefs.edit()
                .putStringSet("extra_trees", new HashSet<>(extraTrees))
                .putStringSet("hidden_folders", new HashSet<>(hiddenFolders))
                .apply();
            loadDeviceMusic();
            return;
        }
        if (requestCode == REQ_PICK_COVER && resultCode == RESULT_OK && data != null && data.getData() != null && currentTrack != null) {
            final Uri picked = data.getData();
            final Track targetTrack = currentTrack;
            artPool.execute(() -> {
                try (InputStream is = getContentResolver().openInputStream(picked)) {
                    Bitmap raw = BitmapFactory.decodeStream(is);
                    if (raw != null) {
                        int maxDim = 1200;
                        float scale = Math.min(1f, (float) maxDim / Math.max(raw.getWidth(), raw.getHeight()));
                        Bitmap hd = scale < 1f
                            ? Bitmap.createScaledBitmap(raw, Math.round(raw.getWidth() * scale), Math.round(raw.getHeight() * scale), true)
                            : raw;
                        try (FileOutputStream out = new FileOutputStream(customCoverFile(targetTrack.id))) {
                            hd.compress(Bitmap.CompressFormat.JPEG, 92, out);
                        }
                        noArtIds.remove(targetTrack.id);
                        fullArtCache.put(targetTrack.id, hd);
                        thumbCache.remove(targetTrack.id);
                        ui.post(() -> {
                            if (currentTrack != null && currentTrack.id == targetTrack.id) {
                                applyArtBitmap(bigArt, bigArtLetter, hd, true);
                                bindMiniDisc(targetTrack);
                            }
                            adapter.notifyDataSetChanged();
                        });
                    }
                } catch (Exception ignored) {}
            });
        }
    }

    private void openPlayerScreen() {
        playerView.animate().cancel();
        playerView.setVisibility(View.VISIBLE);
        playerView.setTranslationY(dp(110));
        playerView.setScaleX(0.95f);
        playerView.setScaleY(0.95f);
        playerView.setAlpha(0f);
        playerView.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(290).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        if (bigArtWrap != null) {
            bigArtWrap.setScaleX(0.91f);
            bigArtWrap.setScaleY(0.91f);
            bigArtWrap.animate().scaleX(1f).scaleY(1f)
                .setDuration(340).setInterpolator(new OvershootInterpolator(1.06f)).start();
        }
        libraryView.setVisibility(View.GONE);
        settingsView.setVisibility(View.GONE);
        miniBar.setVisibility(View.GONE);
    }

    private void closePlayerScreen() {
        libraryView.setVisibility(View.VISIBLE);
        libraryView.setAlpha(0.7f);
        libraryView.animate().alpha(1f).setDuration(220).start();
        if (currentTrack != null) {
            miniBar.setVisibility(View.VISIBLE);
            miniBar.setAlpha(0f);
            miniBar.setTranslationY(dp(18));
            miniBar.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
        }
        playerView.animate().cancel();
        playerView.animate()
            .translationY(dp(220))
            .scaleX(0.94f)
            .scaleY(0.94f)
            .alpha(0f)
            .setDuration(260)
            .setInterpolator(new DecelerateInterpolator(1.3f))
            .withEndAction(() -> {
                playerView.setVisibility(View.GONE);
                playerView.setTranslationY(0f);
                playerView.setScaleX(1f);
                playerView.setScaleY(1f);
                playerView.setAlpha(1f);
            })
            .start();
    }

    private void applyPlaybackSpeed() {
        if (mp != null && Build.VERSION.SDK_INT >= 23) {
            try {
                PlaybackParams params = mp.getPlaybackParams();
                params.setSpeed(speeds[speedIdx]);
                mp.setPlaybackParams(params);
            } catch (Exception ignored) {}
        }
    }

    private void animateArtState() {
        float target = isPlaying ? 1.0f : 0.91f;
        bigArtWrap.animate().scaleX(target).scaleY(target).setDuration(280).setInterpolator(new OvershootInterpolator(1.15f)).start();
        waveSeek.setPlaying(isPlaying);
        miniDisc.setSpinning(isPlaying);
        Palette p = palettes[themeIdx];
        playIcon.setIcon(isPlaying ? IconView.PAUSE : IconView.PLAY, p.onPrimary);
        miniPlayIcon.setIcon(isPlaying ? IconView.PAUSE : IconView.PLAY, p.onPrimary);
    }

    private int sysColor(String resName, int fallback) {
        if (Build.VERSION.SDK_INT >= 31) {
            int id = getResources().getIdentifier(resName, "color", "android");
            if (id != 0) {
                try {
                    return getResources().getColor(id, getTheme());
                } catch (Exception ignored) {}
            }
        }
        return fallback;
    }

    private String toHex(int c) {
        return String.format(Locale.US, "#%06X", (0xFFFFFF & c));
    }

    private void syncSystemPaletteIfNeeded() {
        boolean sysNight = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (appearanceMode == 1) {
            themeIdx = 0;
            if (sysNight) {
                int bg = sysColor("system_neutral1_900", Color.parseColor("#121316"));
                int s1 = sysColor("system_neutral1_800", Color.parseColor("#1B1C20"));
                int s2 = sysColor("system_neutral1_700", Color.parseColor("#24262C"));
                int s3 = sysColor("system_neutral1_600", Color.parseColor("#31343C"));
                int on = sysColor("system_neutral1_50", Color.parseColor("#ECECF2"));
                int sub = sysColor("system_neutral2_200", Color.parseColor("#B5B8C4"));
                int pri = sysColor("system_accent1_200", Color.parseColor("#A8C7FA"));
                int onPri = sysColor("system_accent1_900", Color.parseColor("#062E6F"));
                int priC = sysColor("system_accent1_700", Color.parseColor("#1D4E89"));
                int tert = sysColor("system_accent3_200", Color.parseColor("#C7BFFF"));
                palettes[0] = new Palette("Material You", toHex(bg), toHex(s1), toHex(s2), toHex(s3), toHex(on), toHex(sub), toHex(pri), toHex(onPri), toHex(priC), toHex(tert));
            } else {
                int bg = sysColor("system_neutral1_50", Color.parseColor("#F5F6FA"));
                int s1 = sysColor("system_neutral1_100", Color.parseColor("#ECEEF4"));
                int s2 = sysColor("system_neutral1_200", Color.parseColor("#E0E3EC"));
                int s3 = sysColor("system_neutral1_300", Color.parseColor("#CFD4E0"));
                int on = sysColor("system_neutral1_900", Color.parseColor("#181A20"));
                int sub = sysColor("system_neutral2_600", Color.parseColor("#4F5565"));
                int pri = sysColor("system_accent1_600", Color.parseColor("#1A56DB"));
                int onPri = Color.WHITE;
                int priC = sysColor("system_accent1_100", Color.parseColor("#D8E6FF"));
                int tert = sysColor("system_accent3_600", Color.parseColor("#6D4AFF"));
                palettes[0] = new Palette("Material You", toHex(bg), toHex(s1), toHex(s2), toHex(s3), toHex(on), toHex(sub), toHex(pri), toHex(onPri), toHex(priC), toHex(tert));
            }
        } else if (appearanceMode == 2) {
            themeIdx = 0;
            palettes[0] = new Palette("Oscuro puro", "#000000", "#0C0C10", "#14141B", "#20202A", "#F4F4F8", "#A4A4B6", "#D3BCFD", "#24104A", "#3B226E", "#9CD0FF");
        } else {
            palettes[0] = new Palette("Lavanda", "#141218", "#1d1a22", "#26222c", "#322c3a", "#ece6f0", "#b8afc2", "#d3bcfd", "#381e72", "#4f378a", "#f0b7c5");
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (appearanceMode == 1) {
            syncSystemPaletteIfNeeded();
            applyPalette();
        }
    }

    private void applyAudioEqualizer() {
        if (mp == null) return;
        try {
            int sid = mp.getAudioSessionId();
            if (sid <= 0) return;
            if (audioEq == null || audioEqSessionId != sid) {
                if (audioEq != null) {
                    try { audioEq.release(); } catch (Exception ignored) {}
                }
                audioEqSessionId = sid;
                audioEq = new Equalizer(0, sid);
                audioEq.setEnabled(true);
            }
            short bands = audioEq.getNumberOfBands();
            short[] range = audioEq.getBandLevelRange();
            short minLv = range[0];
            short maxLv = range[1];
            for (short b = 0; b < Math.min((int) bands, 5); b++) {
                short lv = (short) Math.max(minLv, Math.min(maxLv, eqBandLevels[b]));
                audioEq.setBandLevel(b, lv);
            }
        } catch (Exception ignored) {}
    }

    private void openPlayerOptionsDialog() {
        String[] opts = new String[]{
            idleOnlineBtnLabel(),
            tr("Cambiar portada", "Change cover"),
            tr("Velocidad: ", "Speed: ") + speeds[speedIdx] + "×",
            visualizerOn ? tr("Ocultar visualizador", "Hide visualizer") : tr("Mostrar visualizador", "Show visualizer")
        };
        new android.app.AlertDialog.Builder(this)
            .setTitle(currentTrack != null ? currentTrack.title : "Kyoto")
            .setItems(opts, (d, which) -> {
                if (which == 0 && currentTrack != null) {
                    toggleOnlineCoverForTrack(currentTrack);
                } else if (which == 1) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("image/*");
                    startActivityForResult(intent, REQ_PICK_COVER);
                } else if (which == 2) {
                    speedIdx = (speedIdx + 1) % speeds.length;
                    if (speedBtn != null) speedBtn.setText(speeds[speedIdx] + "×");
                    applyPlaybackSpeed();
                } else if (which == 3) {
                    visualizerOn = !visualizerOn;
                    if (miniVisualizer != null) {
                        miniVisualizer.setVisibility(visualizerOn ? View.VISIBLE : View.GONE);
                    }
                    applyPalette();
                }
            })
            .show();
    }

    private void openEqModal() {
        if (eqOverlay == null) {
            eqOverlay = new FrameLayout(this);
            eqOverlay.setBackgroundColor(Color.parseColor("#99000000"));
            eqOverlay.setOnClickListener(v -> eqOverlay.setVisibility(View.GONE));
            eqCard = new LinearLayout(this);
            eqCard.setOrientation(LinearLayout.VERTICAL);
            eqCard.setPadding(dp(18), dp(18), dp(18), dp(18));
            eqCard.setClickable(true);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            clp.setMargins(dp(20), 0, dp(20), 0);
            eqOverlay.addView(eqCard, clp);
            root.addView(eqOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        rebuildEqCard();
        eqOverlay.setVisibility(View.VISIBLE);
        eqCard.setScaleX(0.92f);
        eqCard.setScaleY(0.92f);
        eqCard.setAlpha(0f);
        eqCard.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(210).setInterpolator(new OvershootInterpolator(1.04f)).start();
    }

    private void rebuildEqCard() {
        if (eqCard == null) return;
        eqCard.removeAllViews();
        Palette p = palettes[themeIdx];
        eqCard.setBackground(pill(p.s1, 22));
        TextView title = new TextView(this);
        title.setText(tr("Ecualizador · 5 bandas", "Equalizer · 5 bands"));
        title.setTextColor(p.on);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        eqCard.addView(title);

        String[] pNames = new String[]{"Normal", tr("Bajos", "Bass"), "Vocal", "Rock", "Electro"};
        short[][] pVals = new short[][]{
            {0, 0, 0, 0, 0},
            {550, 350, 0, 120, 220},
            {-120, 120, 420, 320, 40},
            {420, 180, -120, 240, 460},
            {480, 260, -80, 260, 520}
        };
        LinearLayout pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.setMargins(0, dp(10), 0, dp(12));
        for (int i = 0; i < pNames.length; i++) {
            final int pi = i;
            TextView chip = makePillBtn(pNames[i], 6, 7, 10.5f);
            boolean on = (eqPresetIdx == pi);
            chip.setTextColor(on ? p.onPrimary : p.on);
            chip.setBackground(pill(on ? p.primary : p.s2, 12));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < pNames.length - 1) clp.setMargins(0, 0, dp(4), 0);
            chip.setOnClickListener(v -> {
                eqPresetIdx = pi;
                SharedPreferences.Editor ed = prefs.edit().putInt("eq_preset", pi);
                for (int b = 0; b < 5; b++) {
                    eqBandLevels[b] = pVals[pi][b];
                    ed.putInt("eq_band_" + b, eqBandLevels[b]);
                }
                ed.apply();
                applyAudioEqualizer();
                rebuildEqCard();
            });
            pRow.addView(chip, clp);
        }
        eqCard.addView(pRow, prLp);

        String[] freqs = new String[]{"60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"};
        for (int b = 0; b < 5; b++) {
            final int bi = b;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView fTv = new TextView(this);
            fTv.setText(freqs[b]);
            fTv.setTextColor(p.muted);
            fTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            row.addView(fTv, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
            SeekBar sb = new SeekBar(this);
            sb.setMax(1500);
            sb.setProgress(Math.max(0, Math.min(1500, eqBandLevels[b] + 750)));
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar s, int prog, boolean fromUser) {
                    if (fromUser) {
                        eqBandLevels[bi] = (short) (prog - 750);
                        prefs.edit().putInt("eq_band_" + bi, eqBandLevels[bi]).apply();
                        applyAudioEqualizer();
                    }
                }
                public void onStartTrackingTouch(SeekBar s) {}
                public void onStopTrackingTouch(SeekBar s) {}
            });
            row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            eqCard.addView(row);
        }

        TextView closeBtn = makePillBtn(tr("Listo", "Done"), 16, 10, 13f);
        closeBtn.setTextColor(p.onPrimary);
        closeBtn.setBackground(pill(p.primary, 99));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.setMargins(0, dp(12), 0, 0);
        closeBtn.setOnClickListener(v -> eqOverlay.setVisibility(View.GONE));
        eqCard.addView(closeBtn, cbLp);
    }

    private void updateQuickLyricsPreview(int posMs) {
        if (quickLyricsBox == null || qlPrevTv == null || qlCurTv == null || qlNextTv == null) return;
        Palette p = palettes[themeIdx];
        qlPrevTv.setTextColor(p.muted);
        qlCurTv.setTextColor(p.on);
        qlNextTv.setTextColor(p.muted);
        if (activeLyricLines == null || activeLyricLines.isEmpty()) {
            qlPrevTv.setText("");
            qlCurTv.setText(currentTrack != null ? tr("Toca para ver la letra completa", "Tap to open full lyrics") : "");
            qlNextTv.setText("");
            return;
        }
        if (!lyricsSynced) {
            qlPrevTv.setText(activeLyricLines.get(0).text);
            qlCurTv.setText(activeLyricLines.size() > 1 ? activeLyricLines.get(1).text : "");
            qlNextTv.setText(activeLyricLines.size() > 2 ? activeLyricLines.get(2).text : "");
            return;
        }
        int idx = 0;
        for (int i = 0; i < activeLyricLines.size(); i++) {
            int st = activeLyricLines.get(i).timeMs + currentLyricOffsetMs;
            if (posMs >= st) idx = i;
            else break;
        }
        String prev = (idx > 0) ? activeLyricLines.get(idx - 1).text : "";
        String cur = activeLyricLines.get(idx).isBreak ? "♫" : activeLyricLines.get(idx).text;
        String nxt = (idx + 1 < activeLyricLines.size())
            ? (activeLyricLines.get(idx + 1).isBreak ? "♫" : activeLyricLines.get(idx + 1).text)
            : "";
        qlPrevTv.setText(prev);
        qlCurTv.setText(cur);
        qlNextTv.setText(nxt);
    }

    private void applyCoverCornerOutline() {
        if (bigArtWrap == null) return;
        final int mode = artCornerMode;
        Palette p = palettes[themeIdx];
        boolean vinylMode = (mode == 3);
        int bgRad = mode == 1 ? 8 : ((mode == 2 || vinylMode) ? 200 : 26);
        bigArtWrap.setBackground(vinylMode ? null : pill(p.s2, bgRad));
        bigArtWrap.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int w = view.getWidth();
                int h = view.getHeight();
                if (w <= 0 || h <= 0) return;
                float r;
                if (mode == 2 || vinylMode) {
                    r = Math.min(w, h) * 0.5f;
                } else if (mode == 1) {
                    r = dp(8);
                } else {
                    r = dp(26);
                }
                outline.setRoundRect(0, 0, w, h, r);
            }
        });
        bigArtWrap.setClipToOutline(true);
        bigArtWrap.invalidateOutline();
        if (bigVinylDisc != null) {
            bigVinylDisc.setVisibility(vinylMode ? View.VISIBLE : View.GONE);
            bigVinylDisc.setColors(p.primary, p.container, p.bg);
            bigVinylDisc.setSpinning(vinylMode && isPlaying);
            if (currentTrack != null) {
                Bitmap art = fullArtCache.get(currentTrack.id);
                if (art == null) art = thumbCache.get(currentTrack.id);
                String letter = currentTrack.title.isEmpty() ? "♪" : currentTrack.title.substring(0, 1).toUpperCase(Locale.US);
                bigVinylDisc.setArtwork(art, letter);
            }
        }
        if (vinylMode) {
            if (bigArt != null) bigArt.setVisibility(View.GONE);
            if (bigArtLetter != null) bigArtLetter.setVisibility(View.GONE);
        } else if (bigArt != null && currentTrack != null && fullArtCache.get(currentTrack.id) != null) {
            bigArt.setVisibility(View.VISIBLE);
            if (bigArtLetter != null) bigArtLetter.setVisibility(View.GONE);
        }
    }

    private GradientDrawable glassSurface(int baseColor, int radiusDp) {
        int top = Color.argb(
            82,
            Math.min(255, Color.red(baseColor) + 52),
            Math.min(255, Color.green(baseColor) + 52),
            Math.min(255, Color.blue(baseColor) + 60)
        );
        int bot = Color.argb(
            44,
            Math.min(255, Color.red(baseColor) + 18),
            Math.min(255, Color.green(baseColor) + 18),
            Math.min(255, Color.blue(baseColor) + 26)
        );
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, bot});
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(Math.max(1, dp(1)), Color.parseColor("#6EFFFFFF"));
        return gd;
    }

    private LinearLayout makeSettingsZone(Palette p) {
        LinearLayout zone = new LinearLayout(this);
        zone.setOrientation(LinearLayout.VERTICAL);
        zone.setPadding(dp(12), dp(12), dp(12), dp(12));
        zone.setBackground(liquidGlassBeta ? glassSurface(p.s1, 18) : pill(p.s1, 18));
        LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zlp.setMargins(0, 0, 0, dp(12));
        zone.setLayoutParams(zlp);
        return zone;
    }

    private void applyLanguageLabels() {
        if (tabAll != null) tabAll.setText(tr("Canciones", "Songs"));
        if (tabFavs != null) tabFavs.setText(tr("Favoritos", "Favorites"));
        if (coverPickBtn != null) coverPickBtn.setText(tr("Portada", "Cover"));
        if (onlineArtBtn != null) onlineArtBtn.setText(idleOnlineBtnLabel());
        if (drawerPanel != null) {
            String[] drEs = new String[]{
                "Canciones",
                "Favoritos",
                "Videos MP4",
                "Buscar música (BETA)",
                "Novedades · Vinyl Edition",
                "Ajustes"
            };
            String[] drEn = new String[]{
                "Songs",
                "Favorites",
                "MP4 Videos",
                "Search music (BETA)",
                "What's new · Vinyl Edition",
                "Settings"
            };
            int rowIdx = 0;
            for (int i = 0; i < drawerPanel.getChildCount(); i++) {
                View ch = drawerPanel.getChildAt(i);
                if (i == 1 && ch instanceof TextView) {
                    ((TextView) ch).setText(tr("ligero, rápido y gratis", "light, fast and free"));
                } else if (ch instanceof LinearLayout && rowIdx < drEs.length) {
                    LinearLayout row = (LinearLayout) ch;
                    for (int j = 0; j < row.getChildCount(); j++) {
                        View sub = row.getChildAt(j);
                        if (sub instanceof TextView) {
                            ((TextView) sub).setText("en".equals(appLang) ? drEn[rowIdx] : drEs[rowIdx]);
                        }
                    }
                    rowIdx++;
                }
            }
        }
    }

    private void applyPalette() {
        syncSystemPaletteIfNeeded();
        applyLanguageLabels();
        Palette p = palettes[themeIdx];
        if (homeGrabberBar != null) {
            homeGrabberBar.setBackground(pill(withAlpha(p.on, 110), 99));
        }
        if (miniVisualizer != null) {
            miniVisualizer.setColor(Color.parseColor("#D8FFFFFF"));
        }
        if (playerView != null && customBgBitmap == null) {
            playerView.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#282634"), Color.parseColor("#17161E"), Color.parseColor("#0E0D12")}
            ));
        }
        applyCoverCornerOutline();
        if (vizToggleBtn != null) {
            vizToggleBtn.setTextColor(visualizerOn ? p.onPrimary : p.on);
            vizToggleBtn.setBackground(liquidGlassBeta ? glassSurface(visualizerOn ? p.primary : p.s2, 99) : pill(visualizerOn ? p.primary : p.s2, 99));
        }
        if (eqToggleBtn != null) {
            eqToggleBtn.setTextColor(withAlpha(p.on, 225));
            eqToggleBtn.setBackground(null);
        }
        if (miniBar != null && liquidGlassBeta) {
            miniBar.setBackground(glassSurface(p.s1, 22));
        }
        if (drawerPanel != null && liquidGlassBeta) {
            drawerPanel.setBackground(glassSurface(p.bg, 22));
        }
        boolean hasBg = (customBgBitmap != null);
        root.setBackgroundColor(p.bg);
        if (hasBg) {
            int alpha = Math.round((bgDimPct / 100f) * 255f);
            customBgScrim.setBackgroundColor(Color.argb(alpha, 8, 8, 12));
        }
        libraryView.setBackgroundColor(hasBg ? Color.TRANSPARENT : p.bg);
        settingsView.setBackgroundColor(hasBg ? Color.TRANSPARENT : p.bg);
        if (hasBg) {
            playerView.setBackgroundColor(Color.TRANSPARENT);
        } else {
            playerView.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#282634"), Color.parseColor("#17161E"), Color.parseColor("#0E0D12")}
            ));
        }

        int s1Fill = hasBg ? withAlpha(p.s1, 224) : p.s1;
        int s2Fill = hasBg ? withAlpha(p.s2, 224) : p.s2;
        int s3Fill = hasBg ? withAlpha(p.s3, 236) : p.s3;

        searchBox.setBackground(pill(s1Fill, 99));
        searchBox.setTextColor(p.on);
        searchBox.setHintTextColor(p.muted);

        tabAll.setBackground(pill(activeTab == 0 ? p.primary : s1Fill, 99));
        tabAll.setTextColor(activeTab == 0 ? p.onPrimary : p.muted);
        tabFavs.setBackground(pill(activeTab == 1 ? p.primary : s1Fill, 99));
        tabFavs.setTextColor(activeTab == 1 ? p.onPrimary : p.muted);
        if (tabMp4 != null) {
            tabMp4.setBackground(pill(s1Fill, 99));
            tabMp4.setTextColor(p.muted);
        }
        if (mp4LibraryView != null) {
            mp4LibraryView.setBackgroundColor(p.bg);
        }
        if (tabBetaSearch != null) {
            tabBetaSearch.setBackground(pill(p.container, 99));
            tabBetaSearch.setTextColor(p.primary);
        }
        if (onlineSearchView != null) {
            onlineSearchView.setBackgroundColor(p.bg);
        }
        if (bigArtWrap != null) {
            applyCoverCornerOutline();
        }
        if (menuBtnWrap != null && menuBtnIcon != null) {
            menuBtnWrap.setBackground(pill(s1Fill, 99));
            menuBtnIcon.setIcon(IconView.MENU, p.on);
        }
        if (drawerPanel != null) {
            if (liquidGlassBeta) drawerPanel.setBackground(glassSurface(p.bg, 22)); else drawerPanel.setBackgroundColor(p.bg);
            for (int i = 0; i < drawerPanel.getChildCount(); i++) {
                View ch = drawerPanel.getChildAt(i);
                if (ch instanceof TextView) {
                    ((TextView) ch).setTextColor(p.on);
                } else if (ch instanceof LinearLayout) {
                    LinearLayout row = (LinearLayout) ch;
                    row.setBackground(pill(s1Fill, 14));
                    for (int j = 0; j < row.getChildCount(); j++) {
                        View sub = row.getChildAt(j);
                        if (sub instanceof IconView) {
                            IconView iv = (IconView) sub;
                            iv.setIcon(iv.kind, p.primary);
                        } else if (sub instanceof TextView) {
                            ((TextView) sub).setTextColor(p.on);
                        }
                    }
                }
            }
        }
        if (changelogCard != null) {
            changelogCard.setBackground(pill(p.s1, 22));
            for (int i = 0; i < changelogCard.getChildCount(); i++) {
                View ch = changelogCard.getChildAt(i);
                if (ch instanceof TextView) {
                    TextView tv = (TextView) ch;
                    if (i == changelogCard.getChildCount() - 1) {
                        tv.setTextColor(p.onPrimary);
                        tv.setBackground(pill(p.primary, 99));
                    } else {
                        tv.setTextColor(p.on);
                    }
                }
            }
        }

        settingsBtnWrap.setBackground(pill(s2Fill, 99));
        settingsBtnIcon.setIcon(IconView.GEAR, p.on);
        settingsBackWrap.setBackground(pill(s2Fill, 99));
        settingsBackIcon.setIcon(IconView.BACK, p.on);
        settingsTitleTv.setTextColor(p.on);

        miniBar.setBackground(pill(s3Fill, 99));
        miniDisc.setColors(p.primary, p.container, p.bg);
        miniTitle.setTextColor(p.on);
        miniArtist.setTextColor(p.muted);
        miniPlayWrap.setBackground(pill(p.primary, 99));
        miniPlayIcon.setIcon(isPlaying ? IconView.PAUSE : IconView.PLAY, p.onPrimary);

        backBtnWrap.setBackground(pill(s2Fill, 99));
        backIcon.setIcon(IconView.CHEVRON_DOWN, p.on);
        favBtnWrap.setBackground(null);
        boolean isFav = currentTrack != null && favIds.contains(String.valueOf(currentTrack.id));
        favIcon.setIcon(isFav ? IconView.HEART_FILLED : IconView.HEART_OUTLINE, isFav ? p.tertiary : p.muted);

        bigArtWrap.setBackground(pill(p.container, 28));
        bigArtLetter.setTextColor(p.primary);
        nowAlbum.setTextColor(p.muted);
        nowTitle.setTextColor(p.on);
        nowArtist.setTextColor(p.muted);
        curTimeTv.setTextColor(p.muted);
        totTimeTv.setTextColor(p.muted);
        waveSeek.setColors(p.primary, s3Fill);

        prevWrap.setBackground(null);
        prevIcon.setIcon(IconView.PREV, p.on);
        rewWrap.setBackground(pill(s2Fill, 99));
        rewIcon.setIcon(IconView.REW10, p.on);
        playWrap.setBackground(pill(p.primary, isPlaying ? 99 : 22));
        playIcon.setIcon(isPlaying ? IconView.PAUSE : IconView.PLAY, p.onPrimary);
        fwdWrap.setBackground(pill(s2Fill, 99));
        fwdIcon.setIcon(IconView.FWD10, p.on);
        nextWrap.setBackground(null);
        nextIcon.setIcon(IconView.NEXT, p.on);

        shuffleWrap.setBackground(null);
        shuffleIcon.setIcon(IconView.SHUFFLE, shuffle ? p.primary : p.muted);
        boolean lyrOpen = (lyricsPanel != null && lyricsPanel.getVisibility() == View.VISIBLE);
        lyricsWrap.setBackground(null);
        lyricsIcon.setIcon(IconView.MIC, lyrOpen ? p.primary : p.muted);
        if (lyricsPanel != null) {
            int topTint = blendColor(Color.parseColor("#111018"), p.primary, 0.34f);
            int botTint = blendColor(Color.parseColor("#0B0A0F"), p.primary, 0.12f);
            GradientDrawable lyrBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topTint, botTint});
            lyricsPanel.setBackground(lyrBg);
        }
        syncLyricsPlayButton();
        updateBanner.setBackground(pill(p.container, 99));
        updateBanner.setTextColor(p.primary);
        repeatWrap.setBackground(null);
        repeatIcon.setIcon(IconView.REPEAT, repeat ? p.primary : p.muted);
        speedBtn.setBackground(pill(s2Fill, 99));
        speedBtn.setTextColor(p.on);
        adapter.notifyDataSetChanged();
    }

    private boolean isAudioFileName(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.US);
        return low.endsWith(".mp3") || low.endsWith(".flac") || low.endsWith(".m4a")
            || low.endsWith(".aac") || low.endsWith(".ogg") || low.endsWith(".opus")
            || low.endsWith(".wav");
    }

    private void scanTreeFolder(Uri treeUri, String parentDocId, int depth, String folderKey, String folderLabel, List<Track> out, Set<String> seenNames) {
        if (depth > 4) return;
        ContentResolver cr = getContentResolver();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] cols = new String[]{
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor c = cr.query(childrenUri, cols, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    scanTreeFolder(treeUri, docId, depth + 1, folderKey, folderLabel, out, seenNames);
                } else if ((mime != null && mime.startsWith("audio/")) || isAudioFileName(name)) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    String sig = (name != null ? name : docId).toLowerCase(Locale.US);
                    if (seenNames.contains(sig)) continue;
                    seenNames.add(sig);

                    Track t = new Track();
                    t.id = -Math.abs((long) docUri.toString().hashCode()) - 1L;
                    t.uri = docUri;
                    t.filePath = null;
                    t.folderKey = folderKey;
                    t.folderLabel = folderLabel;
                    String fallbackTitle = name != null ? name : "Pista";
                    int dot = fallbackTitle.lastIndexOf('.');
                    if (dot > 0) fallbackTitle = fallbackTitle.substring(0, dot);
                    t.title = fallbackTitle;
                    t.artist = "Desconocido";
                    t.album = folderLabel;
                    t.durationMs = 0L;

                    MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                    try {
                        mmr.setDataSource(MainActivity.this, docUri);
                        String mt = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                        String ma = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                        String mal = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                        String md = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (mt != null && !mt.trim().isEmpty()) t.title = mt.trim();
                        if (ma != null && !ma.trim().isEmpty()) t.artist = ma.trim();
                        if (mal != null && !mal.trim().isEmpty()) t.album = mal.trim();
                        if (md != null) t.durationMs = Long.parseLong(md);
                    } catch (Exception ignored) {
                    } finally {
                        try { mmr.release(); } catch (Exception ignored) {}
                    }
                    out.add(t);
                }
            }
        } catch (Exception ignored) {}
    }

    private void loadDeviceMusic() {
        final Set<String> treesSnapshot = new HashSet<>(extraTrees);
        artPool.execute(() -> {
            List<Track> loaded = new ArrayList<>();
            Set<String> seenFileNames = new HashSet<>();
            ContentResolver cr = getContentResolver();
            Uri col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            String[] proj = new String[]{
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA
            };
            String sel = MediaStore.Audio.Media.IS_MUSIC + "!=0";
            try (Cursor c = cr.query(col, proj, sel, null, MediaStore.Audio.Media.TITLE + " ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        Track t = new Track();
                        t.id = c.getLong(0);
                        t.uri = ContentUris.withAppendedId(col, t.id);
                        t.title = c.getString(1) != null ? c.getString(1) : "Pista";
                        t.artist = c.getString(2) != null ? c.getString(2) : "Desconocido";
                        t.album = c.getString(3) != null ? c.getString(3) : "Álbum";
                        t.durationMs = c.getLong(4);
                        t.filePath = c.getString(5);
                        if (t.filePath != null) {
                            File f = new File(t.filePath);
                            seenFileNames.add(f.getName().toLowerCase(Locale.US));
                            File parent = f.getParentFile();
                            t.folderKey = parent != null ? parent.getAbsolutePath() : "internal";
                            t.folderLabel = parent != null ? parent.getName() : "Almacenamiento";
                        } else {
                            t.folderKey = "internal";
                            t.folderLabel = "Almacenamiento";
                        }
                        loaded.add(t);
                    }
                }
            } catch (Exception ignored) {}

            for (String treeStr : treesSnapshot) {
                try {
                    Uri treeUri = Uri.parse(treeStr);
                    String rootDoc = DocumentsContract.getTreeDocumentId(treeUri);
                    scanTreeFolder(treeUri, rootDoc, 0, "tree:" + treeStr, friendlyTreeLabel(treeStr), loaded, seenFileNames);
                } catch (Exception ignored) {}
            }

            ui.post(() -> {
                allTracks.clear();
                allTracks.addAll(loaded);
                filterTracks();
                if (settingsView.getVisibility() == View.VISIBLE) {
                    rebuildSettingsContent();
                }
            });
        });
    }

    private void filterTracks() {
        shownTracks.clear();
        for (Track t : allTracks) {
            if (hiddenFolders.contains(t.folderKey)) continue;
            if (activeTab == 1 && !favIds.contains(String.valueOf(t.id))) continue;
            if (!query.isEmpty()) {
                String hay = (t.title + " " + t.artist + " " + t.album).toLowerCase(Locale.US);
                if (!hay.contains(query)) continue;
            }
            shownTracks.add(t);
        }
        adapter.notifyDataSetChanged();
    }

    private Bitmap decodeFileSampled(String path, int targetPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        if (targetPx < 512) {
            int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxSide / (sample * 2) >= targetPx) {
                sample *= 2;
            }
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = targetPx >= 512 ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, opts);
    }

    private Bitmap decodeBytesSampled(byte[] data, int targetPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        if (targetPx < 512) {
            int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxSide / (sample * 2) >= targetPx) {
                sample *= 2;
            }
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = targetPx >= 512 ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    // Strictly per-track artwork resolution: isolated per audio file and track ID.
    private Bitmap decodeTrackArtOnly(Track t, int targetPx) {
        File custom = customCoverFile(t.id);
        if (custom.exists() && custom.length() > 0) {
            Bitmap b = decodeFileSampled(custom.getAbsolutePath(), targetPx);
            if (b != null) return b;
        }

        if (!blockedOnlineCoverIds.contains(String.valueOf(t.id))) {
            File online = onlineCoverFile(t.id);
            if (online.exists() && online.length() > 256) {
                Bitmap b = decodeFileSampled(online.getAbsolutePath(), targetPx);
                if (b != null) return b;
            }
        }

        File rustCached = rustCoverFile(t.id);
        if (rustCached.exists() && rustCached.length() > 32) {
            Bitmap b = decodeFileSampled(rustCached.getAbsolutePath(), targetPx);
            if (b != null) return b;
        }

        if (rustReady && !rustCached.exists()) {
            int ok = 0;
            if (t.filePath != null && !t.filePath.isEmpty()) {
                ok = extractEmbeddedCover(t.filePath, rustCached.getAbsolutePath());
            }
            if (ok == 0) {
                try (ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(t.uri, "r")) {
                    if (pfd != null) {
                        ok = extractEmbeddedCoverFd(pfd.getFd(), rustCached.getAbsolutePath());
                    }
                } catch (Exception ignored) {}
            }
            if (ok == 1 && rustCached.exists() && rustCached.length() > 32) {
                Bitmap b = decodeFileSampled(rustCached.getAbsolutePath(), targetPx);
                if (b != null) return b;
            }
        }

        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            if (t.filePath != null && new File(t.filePath).canRead()) {
                mmr.setDataSource(t.filePath);
            } else {
                mmr.setDataSource(MainActivity.this, t.uri);
            }
            byte[] data = mmr.getEmbeddedPicture();
            if (data != null && data.length > 32) {
                Bitmap b = decodeBytesSampled(data, targetPx);
                if (b != null) return b;
            }
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }

        if (t.filePath != null) {
            File audioFile = new File(t.filePath);
            File dir = audioFile.getParentFile();
            if (dir != null && dir.exists()) {
                String stem = audioFile.getName();
                int dot = stem.lastIndexOf('.');
                if (dot > 0) {
                    stem = stem.substring(0, dot);
                    String[] exactSidecars = new String[]{stem + ".jpg", stem + ".png", stem + ".webp"};
                    for (String name : exactSidecars) {
                        File sidecar = new File(dir, name);
                        if (sidecar.exists() && sidecar.length() > 32) {
                            Bitmap b = decodeFileSampled(sidecar.getAbsolutePath(), targetPx);
                            if (b != null) return b;
                        }
                    }
                }
            }
        }

        return null;
    }

    private void bindMiniDisc(final Track t) {
        final long expectedId = t.id;
        final String letter = t.title.isEmpty() ? "♪" : t.title.substring(0, 1).toUpperCase(Locale.US);
        miniDisc.setTag(expectedId);
        Bitmap cached = thumbCache.get(expectedId);
        if (cached != null) {
            miniDisc.setArtwork(cached, letter);
            return;
        }
        miniDisc.setArtwork(null, letter);
        if (noArtIds.contains(expectedId)) return;
        artPool.execute(() -> {
            Bitmap bmp = decodeTrackArtOnly(t, 192);
            if (bmp != null) {
                thumbCache.put(expectedId, bmp);
                final Bitmap ready = bmp;
                ui.post(() -> {
                    Object tag = miniDisc.getTag();
                    if (tag instanceof Long && ((Long) tag).longValue() == expectedId) {
                        miniDisc.setArtwork(ready, letter);
                        if (currentTrack != null && currentTrack.id == expectedId) {
                            pushMediaNotification();
                        }
                    }
                });
            } else {
                noArtIds.add(expectedId);
            }
        });
    }

    private void applyArtBitmap(ImageView target, TextView fallbackLetter, Bitmap bmp, boolean heroView) {
        if (target == bigArt && artCornerMode == 3) {
            target.setVisibility(View.GONE);
            if (fallbackLetter != null) fallbackLetter.setVisibility(View.GONE);
            if (bigVinylDisc != null && currentTrack != null) {
                String lt = currentTrack.title.isEmpty() ? "♪" : currentTrack.title.substring(0, 1).toUpperCase(Locale.US);
                bigVinylDisc.setArtwork(bmp, lt);
            }
            return;
        }
        if (heroView) {
            int maxSide = Math.max(bmp.getWidth(), bmp.getHeight());
            target.setScaleType(maxSide < 360 ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        } else {
            target.setScaleType(ImageView.ScaleType.CENTER_CROP);
        }
        target.setImageBitmap(bmp);
        target.setVisibility(View.VISIBLE);
        if (fallbackLetter != null) fallbackLetter.setVisibility(View.GONE);
    }

    private void bindArt(final Track t, final ImageView target, final TextView fallbackLetter, final boolean highRes) {
        final long expectedId = t.id;
        target.setTag(expectedId);
        Map<Long, Bitmap> cache = highRes ? fullArtCache : thumbCache;
        Bitmap cached = cache.get(expectedId);
        if (cached != null) {
            applyArtBitmap(target, fallbackLetter, cached, highRes);
            return;
        }
        target.setImageDrawable(null);
        target.setVisibility(View.GONE);
        if (fallbackLetter != null) {
            fallbackLetter.setText(t.title.isEmpty() ? "♪" : t.title.substring(0, 1).toUpperCase(Locale.US));
            fallbackLetter.setVisibility(View.VISIBLE);
        }
        if (noArtIds.contains(expectedId)) {
            return;
        }
        artPool.execute(() -> {
            Bitmap bmp = decodeTrackArtOnly(t, highRes ? 1200 : 192);
            if (bmp != null) {
                cache.put(expectedId, bmp);
                final Bitmap ready = bmp;
                ui.post(() -> {
                    Object tag = target.getTag();
                    if (tag instanceof Long && ((Long) tag).longValue() == expectedId) {
                        applyArtBitmap(target, fallbackLetter, ready, highRes);
                    }
                });
            } else {
                noArtIds.add(expectedId);
            }
        });
    }

    private void fadeVolume(final MediaPlayer player, final float from, final float to, final Runnable after) {
        if (!smoothFade || player == null) {
            if (player != null) {
                try { player.setVolume(to, to); } catch (Exception ignored) {}
            }
            if (after != null) after.run();
            return;
        }
        final int steps = 7;
        for (int i = 1; i <= steps; i++) {
            final int step = i;
            ui.postDelayed(() -> {
                try {
                    float v = from + ((to - from) * step) / steps;
                    player.setVolume(v, v);
                    if (step == steps && after != null) after.run();
                } catch (Exception ignored) {}
            }, step * 28L);
        }
    }

    private byte[] httpGetBytes(String urlStr, int maxBytes) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(6500);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "Onda-Player/9.0 (https://github.com/astoodalejandro79-dot/Onda-Player)");
            conn.setRequestProperty("Accept", "application/json, image/*, */*");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                conn = null;
                if (loc != null && !loc.isEmpty()) {
                    return httpGetBytes(loc, maxBytes);
                }
                return null;
            }
            if (code != 200) return null;
            try (InputStream is = conn.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > maxBytes) return null;
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String cleanSearchTerm(String rawText) {
        if (rawText == null) return "";
        String s = rawText.split("[|/]")[0];
        s = s.replaceAll("\\([^)]*\\)", " ").replaceAll("\\[[^]]*\\]", " ");
        s = s.replaceAll("(?i)\\.(mp3|m4a|flac|ogg|opus|wav|aac|wma|3gp|amr|webm|mkv|mp4)$", " ");
        s = s.replaceAll("(?i)\\b(official|audio|video|lyrics|letra|hd|4k|ost|mv|visualizer|feat\\.?.*|ft\\.?.*)\\b", " ");
        s = s.replaceAll("[^\\p{L}\\p{N}'\\-]+", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    private String normalizeMatchText(String raw) {
        if (raw == null) return "";
        String n = Normalizer.normalize(raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        n = n.toLowerCase(Locale.US).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return n.replaceAll("\\s+", " ");
    }

    private String toLetrasSlug(String raw) {
        String norm = normalizeMatchText(raw);
        return norm.replace(' ', '-').replaceAll("^-+|-+$", "");
    }

    private List<String> meaningfulTokens(String raw) {
        List<String> out = new ArrayList<>();
        String norm = normalizeMatchText(raw);
        if (norm.isEmpty()) return out;
        String[] parts = norm.split(" ");
        for (String w : parts) {
            if (w.isEmpty()) continue;
            if (w.length() == 1 && Character.isLetterOrDigit(w.charAt(0)) && w.charAt(0) < 128) {
                continue;
            }
            if ("the".equals(w) || "el".equals(w) || "la".equals(w) || "los".equals(w)
                || "las".equals(w) || "de".equals(w) || "del".equals(w) || "of".equals(w)
                || "and".equals(w) || "en".equals(w) || "to".equals(w) || "in".equals(w)
                || "feat".equals(w) || "ft".equals(w) || "version".equals(w) || "mix".equals(w)
                || "remix".equals(w) || "live".equals(w) || "edit".equals(w) || "remaster".equals(w)
                || "remastered".equals(w)) {
                continue;
            }
            if (!out.contains(w)) out.add(w);
        }
        return out;
    }

    private String[] resolveSearchPair(Track t) {
        String rawTitle = t.title == null ? "" : t.title.trim();
        String rawArtist = t.artist == null ? "" : t.artist.trim();
        String lowArtist = rawArtist.toLowerCase(Locale.US);
        boolean artistUnknown = rawArtist.isEmpty()
            || lowArtist.contains("desconocido")
            || lowArtist.contains("unknown")
            || "<unknown>".equals(lowArtist);
        if (artistUnknown) {
            String[] split = rawTitle.split("\\s+[-–—]\\s+", 2);
            if (split.length == 2 && !split[0].trim().isEmpty() && !split[1].trim().isEmpty()) {
                rawArtist = split[0].trim();
                rawTitle = split[1].trim();
                artistUnknown = false;
            }
        }
        String qt = cleanSearchTerm(rawTitle);
        String qa = artistUnknown ? "" : cleanSearchTerm(rawArtist);
        return new String[]{qt, qa};
    }

    private boolean matchesCandidate(String queryTitle, String queryArtist, String candTitle, String candArtist) {
        String nqt = normalizeMatchText(queryTitle);
        String nct = normalizeMatchText(candTitle);
        if (nqt.isEmpty() || nct.isEmpty()) return false;
        boolean titleOk = nqt.equals(nct);
        if (!titleOk) {
            List<String> qTok = meaningfulTokens(queryTitle);
            List<String> cTok = meaningfulTokens(candTitle);
            if (qTok.isEmpty() || cTok.isEmpty()) return false;
            int overlap = 0;
            for (String w : qTok) {
                if (cTok.contains(w)) overlap++;
            }
            double qRatio = (double) overlap / (double) qTok.size();
            double cRatio = (double) overlap / (double) cTok.size();
            titleOk = (overlap >= 1 && qRatio >= 0.65d && cRatio >= 0.50d);
        }
        if (!titleOk) return false;
        if (queryArtist != null && !queryArtist.isEmpty()) {
            String nqa = normalizeMatchText(queryArtist);
            String nca = normalizeMatchText(candArtist);
            if (nqa.isEmpty() || nca.isEmpty()) return false;
            if (nca.contains(nqa) || nqa.contains(nca)) return true;
            List<String> qaTok = meaningfulTokens(queryArtist);
            List<String> caTok = meaningfulTokens(candArtist);
            if (qaTok.isEmpty() || caTok.isEmpty()) return false;
            int aOverlap = 0;
            for (String w : qaTok) {
                if (caTok.contains(w)) aOverlap++;
            }
            return aOverlap >= 1;
        }
        return true;
    }

    private List<String> findOnlineArtworkCandidates(String qTitle, String qArtist) {
        List<String> out = new ArrayList<>();
        if (qTitle == null || qTitle.isEmpty()) return out;
        String cleanedTitle = qTitle
            .replaceAll("(?i)\\s*[\\(\\[].*?(official|video|audio|lyrics?|letra|hd|4k|visualizer|remaster|live|feat\\.?|ft\\.?).*?[\\)\\]]", "")
            .replaceAll("(?i)\\s+(feat\\.?|ft\\.?)\\s+.*$", "")
            .trim();
        if (cleanedTitle.isEmpty()) cleanedTitle = qTitle;
        String[] queries = (qArtist != null && !qArtist.isEmpty() && !qArtist.toLowerCase(Locale.ROOT).contains("desconocido"))
            ? new String[]{(cleanedTitle + " " + qArtist).trim(), cleanedTitle}
            : new String[]{cleanedTitle};
        for (String queryStr : queries) {
            try {
                String api = "https://itunes.apple.com/search?media=music&entity=song&limit=6&term="
                    + URLEncoder.encode(queryStr, "UTF-8");
                byte[] jsonBytes = httpGetBytes(api, 512 * 1024);
                if (jsonBytes != null) {
                    JSONObject obj = new JSONObject(new String(jsonBytes, StandardCharsets.UTF_8));
                    JSONArray results = obj.optJSONArray("results");
                    if (results != null) {
                        for (int i = 0; i < results.length(); i++) {
                            String art100 = results.getJSONObject(i).optString("artworkUrl100", "");
                            if (!art100.isEmpty() && !"null".equals(art100)) {
                                out.add(art100.replace("100x100bb", "600x600bb").replace("100x100", "600x600"));
                                out.add(art100.replace("100x100bb", "1200x1200bb").replace("100x100", "1200x1200"));
                                out.add(art100);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
            try {
                String dz = "https://api.deezer.com/search?limit=6&q=" + URLEncoder.encode(queryStr, "UTF-8");
                byte[] dzBytes = httpGetBytes(dz, 512 * 1024);
                if (dzBytes != null) {
                    JSONObject obj = new JSONObject(new String(dzBytes, StandardCharsets.UTF_8));
                    JSONArray data = obj.optJSONArray("data");
                    if (data != null) {
                        for (int i = 0; i < data.length(); i++) {
                            JSONObject alb = data.getJSONObject(i).optJSONObject("album");
                            if (alb != null) {
                                String xl = alb.optString("cover_xl", "");
                                String big = alb.optString("cover_big", "");
                                String med = alb.optString("cover_medium", "");
                                if (!xl.isEmpty() && !"null".equals(xl)) out.add(xl);
                                if (!big.isEmpty() && !"null".equals(big)) out.add(big);
                                if (!med.isEmpty() && !"null".equals(med)) out.add(med);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
            try {
                String au = "https://api.audius.co/v1/tracks/search?app_name=onda&query="
                    + URLEncoder.encode(queryStr, "UTF-8");
                byte[] auBytes = httpGetBytes(au, 512 * 1024);
                if (auBytes != null) {
                    JSONObject obj = new JSONObject(new String(auBytes, StandardCharsets.UTF_8));
                    JSONArray arr = obj.optJSONArray("data");
                    if (arr != null) {
                        for (int i = 0; i < Math.min(4, arr.length()); i++) {
                            JSONObject aw = arr.getJSONObject(i).optJSONObject("artwork");
                            if (aw != null) {
                                String a1 = aw.optString("1000x1000", "");
                                String a2 = aw.optString("480x480", "");
                                if (!a1.isEmpty() && !"null".equals(a1)) out.add(a1);
                                if (!a2.isEmpty() && !"null".equals(a2)) out.add(a2);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    private String idleOnlineBtnLabel() {
        if (currentTrack != null && onlineCoverFile(currentTrack.id).exists()
            && !blockedOnlineCoverIds.contains(String.valueOf(currentTrack.id))) {
            return tr("Quitar HD", "Remove HD");
        }
        return "HD online";
    }

    private void updateOnlineArtBtnLabel() {
        ui.post(() -> {
            if (onlineArtBtn != null) {
                onlineArtBtn.setText(idleOnlineBtnLabel());
            }
        });
    }

    private void flashOnlineBtn(final String msg) {
        ui.post(() -> {
            if (onlineArtBtn != null) {
                onlineArtBtn.setText(msg);
                ui.postDelayed(() -> {
                    if (onlineArtBtn != null) onlineArtBtn.setText(idleOnlineBtnLabel());
                }, 1500);
            }
        });
    }

    private void persistBlockedOnlineCovers() {
        if (prefs != null) {
            prefs.edit().putStringSet("blocked_online_covers", new HashSet<>(blockedOnlineCoverIds)).apply();
        }
    }

    private void toggleOnlineCoverForTrack(final Track t) {
        if (t == null) return;
        File online = onlineCoverFile(t.id);
        String key = String.valueOf(t.id);
        if (online.exists() && !blockedOnlineCoverIds.contains(key)) {
            online.delete();
            blockedOnlineCoverIds.add(key);
            persistBlockedOnlineCovers();
            fullArtCache.remove(t.id);
            thumbCache.remove(t.id);
            noArtIds.remove(t.id);
            bindArt(t, bigArt, bigArtLetter, true);
            bindMiniDisc(t);
            pushMediaNotification();
            adapter.notifyDataSetChanged();
            flashOnlineBtn("HD quitada");
        } else {
            blockedOnlineCoverIds.remove(key);
            persistBlockedOnlineCovers();
            fetchOnlineCoverForTrack(t, true);
        }
    }

    private void fetchOnlineCoverForTrack(final Track t, final boolean force) {
        if (t == null || !force) return;
        String key = String.valueOf(t.id);
        ui.post(() -> { if (onlineArtBtn != null) onlineArtBtn.setText("Buscando..."); });
        netPool.execute(() -> {
            boolean saved = false;
            try {
                String[] pair = resolveSearchPair(t);
                String qTitle = pair[0];
                String qArtist = pair[1];
                List<String> candidates = findOnlineArtworkCandidates(qTitle, qArtist);
                for (String artUrl : candidates) {
                    byte[] imgBytes = httpGetBytes(artUrl, 8 * 1024 * 1024);
                    if (imgBytes != null && imgBytes.length > 512) {
                        File out = onlineCoverFile(t.id);
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            fos.write(imgBytes);
                        }
                        Bitmap hd = decodeFileSampled(out.getAbsolutePath(), 1200);
                        Bitmap sm = decodeFileSampled(out.getAbsolutePath(), 192);
                        if (hd != null) {
                            saved = true;
                            blockedOnlineCoverIds.remove(key);
                            persistBlockedOnlineCovers();
                            noArtIds.remove(t.id);
                            fullArtCache.put(t.id, hd);
                            if (sm != null) thumbCache.put(t.id, sm);
                            ui.post(() -> {
                                if (currentTrack != null && currentTrack.id == t.id) {
                                    applyArtBitmap(bigArt, bigArtLetter, hd, true);
                                    bindMiniDisc(t);
                                    pushMediaNotification();
                                }
                                adapter.notifyDataSetChanged();
                            });
                            break;
                        } else {
                            out.delete();
                        }
                    }
                }
            } catch (Exception ignored) {}
            flashOnlineBtn(saved ? "HD lista" : "Sin coincidencia");
        });
    }

    private boolean isNewerTag(String remoteTag, String localVer) {
        try {
            String r = remoteTag.replaceAll("[^0-9.]", "");
            String l = localVer.replaceAll("[^0-9.]", "");
            String[] rp = r.split("\\.");
            String[] lp = l.split("\\.");
            int max = Math.max(rp.length, lp.length);
            for (int i = 0; i < max; i++) {
                int rv = (i < rp.length && !rp[i].isEmpty()) ? Integer.parseInt(rp[i]) : 0;
                int lv = (i < lp.length && !lp[i].isEmpty()) ? Integer.parseInt(lp[i]) : 0;
                if (rv != lv) return rv > lv;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void checkForAppUpdate() {
        netPool.execute(() -> {
            try {
                byte[] resp = httpGetBytes("https://api.github.com/repos/astoodalejandro79-dot/Onda-Player/releases/latest", 256 * 1024);
                if (resp == null) return;
                JSONObject obj = new JSONObject(new String(resp, StandardCharsets.UTF_8));
                String tag = obj.optString("tag_name", "").trim();
                String html = obj.optString("html_url", "").trim();
                if (!tag.isEmpty() && isNewerTag(tag, "9.3")) {
                    if (!html.isEmpty()) latestReleaseUrl = html;
                    final String label = "Nueva actualización " + tag + " disponible · Descargar";
                    ui.post(() -> {
                        if (updateBanner != null) {
                            updateBanner.setText(label);
                            updateBanner.setVisibility(View.VISIBLE);
                        }
                    });
                }
            } catch (Exception ignored) {}
        });
    }

    private String decodeHtmlEntities(String s) {
        if (s == null || s.isEmpty()) return "";
        String out = s.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ");
        StringBuffer sb = new StringBuffer();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(out);
        while (m.find()) {
            try {
                String code = m.group(1);
                int cp = code.startsWith("x") || code.startsWith("X")
                    ? Integer.parseInt(code.substring(1), 16)
                    : Integer.parseInt(code, 10);
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Exception ignored) {}
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private String parseLetrasComHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        String[] markers = new String[]{"lyric-original", "cnt-letra"};
        int divStart = -1;
        for (String mk : markers) {
            int pos = html.indexOf(mk);
            if (pos >= 0) {
                divStart = html.indexOf('>', pos);
                if (divStart >= 0) {
                    divStart++;
                    break;
                }
            }
        }
        if (divStart < 0) return "";
        int depth = 1;
        int cursor = divStart;
        int len = html.length();
        String lower = html.toLowerCase(Locale.US);
        int divEnd = -1;
        while (cursor < len && depth > 0) {
            int nextOpen = lower.indexOf("<div", cursor);
            int nextClose = lower.indexOf("</div>", cursor);
            if (nextClose < 0) break;
            if (nextOpen >= 0 && nextOpen < nextClose) {
                depth++;
                cursor = nextOpen + 4;
            } else {
                depth--;
                if (depth == 0) {
                    divEnd = nextClose;
                    break;
                }
                cursor = nextClose + 6;
            }
        }
        if (divEnd <= divStart) return "";
        String inner = html.substring(divStart, divEnd);
        inner = inner.replaceAll("(?is)<script[^>]*>.*?</script>", "");
        inner = inner.replaceAll("(?is)<style[^>]*>.*?</style>", "");
        inner = inner.replaceAll("(?i)<br\\s*/?>", "\n");
        inner = inner.replaceAll("(?i)</p>", "\n\n");
        inner = inner.replaceAll("<[^>]+>", "");
        inner = decodeHtmlEntities(inner);
        inner = inner.replace("\r\n", "\n").replace("\r", "\n");
        inner = inner.replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n").trim();
        return inner.length() >= 20 ? inner : "";
    }

    private String fetchFromLetrasCom(String qt, String qa) {
        if (qt == null || qt.isEmpty()) return "";
        String[] queries = (qa != null && !qa.isEmpty())
            ? new String[]{(qt + " " + qa).trim(), qt}
            : new String[]{qt};
        for (String searchQ : queries) {
            try {
                String solrUrl = "https://solr.sscdn.co/letras/m1/?q="
                    + URLEncoder.encode(searchQ, "UTF-8") + "&wt=json";
                byte[] solrBytes = httpGetBytes(solrUrl, 512 * 1024);
                if (solrBytes != null) {
                    String raw = new String(solrBytes, StandardCharsets.UTF_8);
                    int jStart = raw.indexOf('{');
                    int jEnd = raw.lastIndexOf('}');
                    if (jStart >= 0 && jEnd > jStart) {
                        JSONObject root = new JSONObject(raw.substring(jStart, jEnd + 1));
                        JSONObject resp = root.optJSONObject("response");
                        JSONArray docs = resp != null ? resp.optJSONArray("docs") : null;
                        if (docs != null) {
                            int limit = Math.min(docs.length(), 4);
                            for (int i = 0; i < limit; i++) {
                                JSONObject d = docs.getJSONObject(i);
                                String dns = d.optString("dns", "").trim();
                                String slug = d.optString("url", "").trim();
                                if (dns.isEmpty() || slug.isEmpty() || "null".equals(dns) || "null".equals(slug)) {
                                    continue;
                                }
                                String pageUrl = "https://www.letras.com/" + dns + "/" + slug + "/";
                                byte[] pageBytes = httpGetBytes(pageUrl, 1024 * 1024);
                                if (pageBytes != null) {
                                    String parsed = parseLetrasComHtml(new String(pageBytes, StandardCharsets.UTF_8));
                                    if (!parsed.isEmpty()) return parsed;
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
        if (qa != null && !qa.isEmpty()) {
            try {
                String aSlug = toLetrasSlug(qa);
                String tSlug = toLetrasSlug(qt);
                if (!aSlug.isEmpty() && !tSlug.isEmpty()) {
                    String directUrl = "https://www.letras.com/" + aSlug + "/" + tSlug + "/";
                    byte[] pageBytes = httpGetBytes(directUrl, 1024 * 1024);
                    if (pageBytes != null) {
                        String parsed = parseLetrasComHtml(new String(pageBytes, StandardCharsets.UTF_8));
                        if (!parsed.isEmpty()) return parsed;
                    }
                }
            } catch (Exception ignored) {}
        }
        return "";
    }

    private String formatLyricsText(JSONObject item) {
        if (item == null) return "";
        if (!item.isNull("plainLyrics")) {
            String plain = item.optString("plainLyrics", "").trim();
            if (!plain.isEmpty() && !"null".equals(plain)) return plain;
        }
        if (!item.isNull("syncedLyrics")) {
            String synced = item.optString("syncedLyrics", "").trim();
            if (!synced.isEmpty() && !"null".equals(synced)) {
                return synced.replaceAll("\\[\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?\\]\\s*", "").trim();
            }
        }
        if (!item.isNull("lyrics")) {
            String ovh = item.optString("lyrics", "").trim();
            if (!ovh.isEmpty() && !"null".equals(ovh)) {
                return ovh.replace("\r\n", "\n").replace("\r", "\n").trim();
            }
        }
        return "";
    }

    private int blendColor(int base, int tint, float ratio) {
        int r = Math.round(Color.red(base) * (1f - ratio) + Color.red(tint) * ratio);
        int g = Math.round(Color.green(base) * (1f - ratio) + Color.green(tint) * ratio);
        int b = Math.round(Color.blue(base) * (1f - ratio) + Color.blue(tint) * ratio);
        return Color.rgb(Math.max(0, Math.min(255, r)), Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, b)));
    }

    private void syncLyricsPlayButton() {
        if (lyricsPlayIcon != null) {
            lyricsPlayIcon.setIcon(isPlaying ? IconView.PAUSE : IconView.PLAY, Color.parseColor("#141218"));
        }
    }

    private String lyricOffsetKey(long trackId) {
        return "lyric_sync_offset_" + trackId;
    }

    private void updateLyricsBadgeLabel() {
        if (lyricsModeBadge == null) return;
        if (lyricsSynced) {
            if (currentLyricOffsetMs == 0) {
                lyricsModeBadge.setText(lyricsSyncLabel);
            } else {
                String sign = currentLyricOffsetMs > 0 ? "+" : "";
                lyricsModeBadge.setText(String.format(Locale.US, "%s%.1fs", sign, currentLyricOffsetMs / 1000.0));
            }
        }
    }

    private void adjustLyricOffset(int deltaMs) {
        if (currentTrack == null) return;
        currentLyricOffsetMs = Math.max(-15000, Math.min(15000, currentLyricOffsetMs + deltaMs));
        if (prefs != null) {
            prefs.edit().putInt(lyricOffsetKey(currentTrack.id), currentLyricOffsetMs).apply();
        }
        updateLyricsBadgeLabel();
        lastActiveLyricIdx = -2;
        if (mp != null) {
            try {
                updateSyncedLyricsProgress(mp.getCurrentPosition(), Math.max(1, mp.getDuration()));
            } catch (Exception ignored) {}
        }
    }

    private List<LyricLine> parseLrcLines(String rawLrc) {
        List<LyricLine> out = new ArrayList<>();
        if (rawLrc == null || rawLrc.isEmpty()) return out;
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?\\]");
        String[] rows = rawLrc.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        for (String row : rows) {
            java.util.regex.Matcher m = pat.matcher(row);
            List<Integer> stamps = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                int mins = Integer.parseInt(m.group(1));
                int secs = Integer.parseInt(m.group(2));
                String frac = m.group(3);
                int ms = 0;
                if (frac != null && !frac.isEmpty()) {
                    if (frac.length() == 1) ms = Integer.parseInt(frac) * 100;
                    else if (frac.length() == 2) ms = Integer.parseInt(frac) * 10;
                    else ms = Integer.parseInt(frac.substring(0, 3));
                }
                stamps.add(mins * 60000 + secs * 1000 + ms);
                lastEnd = m.end();
            }
            String lyricText = row.substring(lastEnd).trim();
            if (!stamps.isEmpty() && !lyricText.isEmpty()) {
                if ("♪".equals(lyricText) || "...".equals(lyricText) || "•".equals(lyricText)) {
                    continue;
                }
                for (int st : stamps) {
                    out.add(new LyricLine(st, lyricText, false));
                }
            }
        }
        java.util.Collections.sort(out, (a, b) -> Integer.compare(a.timeMs, b.timeMs));
        if (out.isEmpty()) return out;
        List<LyricLine> withNotes = new ArrayList<>();
        if (out.get(0).timeMs >= 2600) {
            withNotes.add(new LyricLine(0, "♫", true));
        }
        for (int i = 0; i < out.size(); i++) {
            LyricLine cur = out.get(i);
            withNotes.add(cur);
            if (i + 1 < out.size()) {
                LyricLine nxt = out.get(i + 1);
                int gap = nxt.timeMs - cur.timeMs;
                if (gap >= 6800) {
                    int noteStart = cur.timeMs + Math.min(4400, gap / 2);
                    if (noteStart < nxt.timeMs - 1400) {
                        withNotes.add(new LyricLine(noteStart, "♫", true));
                    }
                }
            }
        }
        return withNotes;
    }

    private boolean isUsableSyncedList(List<LyricLine> lines, int trackDurMs) {
        if (lines == null) return false;
        int vocalCount = 0;
        int firstVocalMs = -1;
        for (LyricLine ln : lines) {
            if (!ln.isBreak) {
                vocalCount++;
                if (firstVocalMs < 0) firstVocalMs = ln.timeMs;
            }
        }
        if (vocalCount < 4 || firstVocalMs < 0 || firstVocalMs > 65000) return false;
        if (trackDurMs > 15000 && firstVocalMs > Math.round(trackDurMs * 0.55f)) return false;
        return true;
    }

    private String buildProportionalLrc(String plainLyrics, int trackDurMs) {
        if (plainLyrics == null || plainLyrics.trim().isEmpty() || trackDurMs < 15000) return "";
        String[] rows = plainLyrics.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        List<String> vocalLines = new ArrayList<>();
        for (String r : rows) {
            String t = r.trim();
            if (!t.isEmpty() && !t.startsWith("[")) {
                vocalLines.add(t);
            }
        }
        if (vocalLines.size() < 4) return "";
        int startMs = Math.min(7000, Math.round(trackDurMs * 0.05f));
        int endMs = Math.max(startMs + 8000, Math.round(trackDurMs * 0.94f));
        int span = endMs - startMs;
        long totalWeight = 0L;
        int[] weights = new int[vocalLines.size()];
        for (int i = 0; i < vocalLines.size(); i++) {
            int w = Math.max(8, Math.min(70, vocalLines.get(i).length()));
            weights[i] = w;
            totalWeight += w;
        }
        StringBuilder sb = new StringBuilder();
        long acc = 0L;
        for (int i = 0; i < vocalLines.size(); i++) {
            int tMs = startMs + (int) Math.round((span * (double) acc) / Math.max(1L, totalWeight));
            int mins = tMs / 60000;
            int secs = (tMs % 60000) / 1000;
            int cs = (tMs % 1000) / 10;
            sb.append(String.format(Locale.US, "[%02d:%02d.%02d]%s\n", mins, secs, cs, vocalLines.get(i)));
            acc += weights[i];
        }
        return sb.toString().trim();
    }

    private void renderLyricsStatus(String message) {
        activeLyricLines.clear();
        lyricsSynced = false;
        lastActiveLyricIdx = -1;
        if (lyricsModeBadge != null) lyricsModeBadge.setText("Letra");
        if (lyricsSyncMinusBtn != null) lyricsSyncMinusBtn.setVisibility(View.GONE);
        if (lyricsSyncPlusBtn != null) lyricsSyncPlusBtn.setVisibility(View.GONE);
        if (lyricsRhythmDots != null) lyricsRhythmDots.setVisibility(View.GONE);
        if (lyricsLinesBox != null) {
            lyricsLinesBox.removeAllViews();
            lyricsBodyTv.setText(message);
            lyricsBodyTv.setTextColor(Color.parseColor("#CCFFFFFF"));
            lyricsBodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
            lyricsLinesBox.addView(lyricsBodyTv);
        }
    }

    private void renderLyricsPayload(String payload) {
        if (lyricsLinesBox == null) return;
        activeLyricLines.clear();
        lastActiveLyricIdx = -1;
        lyricsLinesBox.removeAllViews();

        if (payload == null || payload.trim().isEmpty()) {
            renderLyricsStatus("No se encontró letra para esta canción.");
            return;
        }

        int curDurMs = 0;
        if (mp != null) {
            try {
                curDurMs = Math.max(0, mp.getDuration());
            } catch (Exception ignored) {}
        }

        boolean isRealLrc = payload.startsWith("@LRC\n");
        boolean isAutoLrc = payload.startsWith("@AUTO\n");
        if (isRealLrc || isAutoLrc) {
            String rawLrc = payload.substring(payload.indexOf('\n') + 1);
            List<LyricLine> parsed = parseLrcLines(rawLrc);
            if (isUsableSyncedList(parsed, curDurMs)) {
                lyricsSynced = true;
                lyricsSyncLabel = isRealLrc ? "Sincronizada" : "Auto-sync";
                if (lyricsSyncMinusBtn != null) lyricsSyncMinusBtn.setVisibility(View.VISIBLE);
                if (lyricsSyncPlusBtn != null) lyricsSyncPlusBtn.setVisibility(View.VISIBLE);
                updateLyricsBadgeLabel();
                for (int i = 0; i < parsed.size(); i++) {
                    final LyricLine line = parsed.get(i);
                    View.OnClickListener seekClick = v -> {
                        if (mp != null) {
                            try {
                                mp.seekTo(line.timeMs);
                                lastUserLyricTouchMs = 0L;
                                updateSyncedLyricsProgress(line.timeMs, Math.max(1, mp.getDuration()));
                            } catch (Exception ignored) {}
                        }
                    };
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.setMargins(0, dp(3), 0, dp(3));
                    if (line.isBreak) {
                        LinearLayout noteRow = new LinearLayout(this);
                        noteRow.setOrientation(LinearLayout.HORIZONTAL);
                        noteRow.setGravity(Gravity.CENTER_VERTICAL);
                        noteRow.setPadding(dp(12), dp(8), dp(12), dp(8));
                        TextView glyph = new TextView(this);
                        glyph.setText("♫");
                        glyph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
                        glyph.setTypeface(Typeface.DEFAULT_BOLD);
                        glyph.setTextColor(Color.parseColor("#66FFFFFF"));
                        noteRow.addView(glyph);
                        noteRow.setOnClickListener(seekClick);
                        lyricsLinesBox.addView(noteRow, lp);
                        line.view = noteRow;
                        line.glyphView = glyph;
                    } else {
                        TextView tv = new TextView(this);
                        float baseSp = lyricSizeMode == 0 ? 18f : (lyricSizeMode == 2 ? 25f : 21f);
                        tv.setText(line.text);
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp);
                        tv.setGravity(lyricAlignCenter ? Gravity.CENTER_HORIZONTAL : Gravity.START);
                        tv.setTypeface(Typeface.DEFAULT_BOLD);
                        tv.setTextColor(Color.parseColor("#8CFFFFFF"));
                        tv.setLineSpacing(dp(3), 1.08f);
                        tv.setPadding(dp(10), dp(10), dp(10), dp(10));
                        tv.setPivotX(0f);
                        tv.setOnClickListener(seekClick);
                        lyricsLinesBox.addView(tv, lp);
                        line.view = tv;
                        line.glyphView = tv;
                    }
                    activeLyricLines.add(line);
                }
                if (lyricsScroll != null) lyricsScroll.scrollTo(0, 0);
                if (mp != null) {
                    try {
                        updateSyncedLyricsProgress(mp.getCurrentPosition(), Math.max(1, mp.getDuration()));
                    } catch (Exception ignored) {}
                }
                return;
            }
            payload = rawLrc.replaceAll("\\[\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?\\]\\s*", "").trim();
        }

        lyricsSynced = false;
        if (lyricsSyncMinusBtn != null) lyricsSyncMinusBtn.setVisibility(View.GONE);
        if (lyricsSyncPlusBtn != null) lyricsSyncPlusBtn.setVisibility(View.GONE);
        if (lyricsModeBadge != null) lyricsModeBadge.setText("Letra");
        if (lyricsRhythmDots != null) lyricsRhythmDots.setVisibility(View.GONE);
        String[] rows = payload.replace("\r\n", "\n").replace("\r", "\n").split("\n");
        for (String row : rows) {
            String trimmed = row.trim();
            if (trimmed.isEmpty()) {
                View gap = new View(this);
                lyricsLinesBox.addView(gap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)));
                continue;
            }
            TextView tv = new TextView(this);
            float plainSp = lyricSizeMode == 0 ? 17.5f : (lyricSizeMode == 2 ? 24f : 20.5f);
            tv.setText(trimmed);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, plainSp);
            tv.setGravity(lyricAlignCenter ? Gravity.CENTER_HORIZONTAL : Gravity.START);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(Color.parseColor("#EBFFFFFF"));
            tv.setLineSpacing(dp(4), 1.10f);
            tv.setPadding(dp(6), dp(5), dp(6), dp(5));
            lyricsLinesBox.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (lyricsScroll != null) lyricsScroll.scrollTo(0, 0);
    }

    private void stepActiveMusicalNote() {
        if (lyricsPanel == null || lyricsPanel.getVisibility() != View.VISIBLE || !lyricsSynced) return;
        if (lastActiveLyricIdx < 0 || lastActiveLyricIdx >= activeLyricLines.size()) return;
        LyricLine cur = activeLyricLines.get(lastActiveLyricIdx);
        if (!cur.isBreak || cur.glyphView == null) return;
        TextView glyph = cur.glyphView;
        if (!isPlaying) {
            glyph.setRotation(0f);
            glyph.setTranslationY(0f);
            return;
        }
        noteAnimPhase += 0.18f;
        float sway = (float) Math.sin(noteAnimPhase) * 11f;
        float bob = -Math.abs((float) Math.sin(noteAnimPhase * 1.15f)) * dp(5);
        float pulse = 1.08f + 0.14f * (((float) Math.sin(noteAnimPhase * 2.0f) + 1f) * 0.5f);
        glyph.setRotation(sway);
        glyph.setTranslationY(bob);
        glyph.setScaleX(pulse);
        glyph.setScaleY(pulse);
    }

    private void updateSyncedLyricsProgress(int posMs, int durMs) {
        if (lyricsPanel == null || lyricsPanel.getVisibility() != View.VISIBLE) return;
        syncLyricsPlayButton();
        if (lyricsCurTimeTv != null) lyricsCurTimeTv.setText(fmt(posMs));
        if (lyricsTotTimeTv != null) lyricsTotTimeTv.setText(fmt(durMs));
        if (lyricsProgFill != null && lyricsProgFill.getParent() instanceof View) {
            int fullW = ((View) lyricsProgFill.getParent()).getWidth();
            if (fullW > 0) {
                ViewGroup.LayoutParams lp = lyricsProgFill.getLayoutParams();
                int targetW = Math.max(0, Math.min(fullW, Math.round((fullW * (float) posMs) / Math.max(1f, (float) durMs))));
                if (lp.width != targetW) {
                    lp.width = targetW;
                    lyricsProgFill.setLayoutParams(lp);
                }
            }
        }
        if (!lyricsSynced || activeLyricLines.isEmpty()) {
            return;
        }

        int activeIdx = -1;
        for (int i = 0; i < activeLyricLines.size(); i++) {
            int lineStart = activeLyricLines.get(i).timeMs + currentLyricOffsetMs;
            if (posMs >= lineStart) {
                activeIdx = i;
            } else {
                break;
            }
        }

        if (activeIdx == lastActiveLyricIdx) return;
        lastActiveLyricIdx = activeIdx;
        for (int i = 0; i < activeLyricLines.size(); i++) {
            LyricLine item = activeLyricLines.get(i);
            View container = item.view;
            TextView gv = item.glyphView;
            if (container == null || gv == null) continue;
            if (item.isBreak) {
                container.setBackground(i == activeIdx ? pill(Color.parseColor("#24FFFFFF"), 12) : null);
                gv.setTextColor(Color.parseColor(i == activeIdx ? "#FFFFFFFF" : "#66FFFFFF"));
                gv.setTextSize(TypedValue.COMPLEX_UNIT_SP, i == activeIdx ? 26f : 19f);
                if (i != activeIdx) {
                    gv.setRotation(0f);
                    gv.setTranslationY(0f);
                    gv.setScaleX(1f);
                    gv.setScaleY(1f);
                }
            } else if (i == activeIdx) {
                item.lastLitChars = -1;
                gv.setText(item.text);
                gv.setTextColor(Color.WHITE);
                container.setBackground(pill(Color.parseColor("#1DFFFFFF"), 12));
                gv.animate().scaleX(1.03f).scaleY(1.03f).alpha(1f).setDuration(200).start();
            } else if (i < activeIdx) {
                item.lastLitChars = -1;
                gv.setText(item.text);
                gv.setTextColor(Color.parseColor("#66FFFFFF"));
                container.setBackground(null);
                gv.animate().scaleX(1f).scaleY(1f).alpha(0.70f).setDuration(200).start();
            } else {
                item.lastLitChars = -1;
                gv.setText(item.text);
                gv.setTextColor(Color.parseColor("#9CFFFFFF"));
                container.setBackground(null);
                gv.animate().scaleX(1f).scaleY(1f).alpha(0.86f).setDuration(200).start();
            }
        }
        if (activeIdx >= 0 && lyricsScroll != null && (System.currentTimeMillis() - lastUserLyricTouchMs) > 3800L) {
            View activeV = activeLyricLines.get(activeIdx).view;
            if (activeV != null) {
                int targetY = Math.max(0, activeV.getTop() - (lyricsScroll.getHeight() / 3));
                lyricsScroll.smoothScrollTo(0, targetY);
            }
        }
    }

    private void loadLyricsForTrack(final Track t) {
        if (t == null) return;
        currentLyricOffsetMs = (prefs != null) ? prefs.getInt(lyricOffsetKey(t.id), 0) : 0;
        if (lyricsTitleTv != null) lyricsTitleTv.setText(t.title);
        if (lyricsArtistTv != null) lyricsArtistTv.setText(t.artist);
        syncLyricsPlayButton();
        File cached = lyricsFile(t.id);
        if (cached.exists() && cached.length() > 4) {
            try (InputStream is = new java.io.FileInputStream(cached); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                String text = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
                if (!text.isEmpty() && !"null".equals(text)) {
                    ui.post(() -> {
                        if (currentTrack != null && currentTrack.id == t.id) {
                            renderLyricsPayload(text);
                        }
                    });
                    return;
                }
            } catch (Exception ignored) {}
        }
        int durMsTmp = 0;
        if (mp != null) {
            try {
                int d = mp.getDuration();
                if (d > 5000) durMsTmp = d;
            } catch (Exception ignored) {}
        }
        final int targetDurMs = durMsTmp;
        final double targetSecs = targetDurMs > 5000 ? (targetDurMs / 1000.0d) : -1d;
        ui.post(() -> renderLyricsStatus("Buscando letra sincronizada..."));
        netPool.execute(() -> {
            String[] pair = resolveSearchPair(t);
            String qt = pair[0];
            String qa = pair[1];
            String payload = "";

            if (!qt.isEmpty()) {
                if (!qa.isEmpty()) {
                    try {
                        String exactGet = "https://lrclib.net/api/get?track_name="
                            + URLEncoder.encode(qt, "UTF-8")
                            + "&artist_name=" + URLEncoder.encode(qa, "UTF-8")
                            + (targetSecs > 5d ? ("&duration=" + Math.round(targetSecs)) : "");
                        byte[] exResp = httpGetBytes(exactGet, 512 * 1024);
                        if (exResp != null) {
                            JSONObject exObj = new JSONObject(new String(exResp, StandardCharsets.UTF_8));
                            if (!exObj.isNull("syncedLyrics")) {
                                String exSync = exObj.optString("syncedLyrics", "").trim();
                                if (!exSync.isEmpty() && !"null".equals(exSync) && exSync.contains("[")) {
                                    List<LyricLine> check = parseLrcLines(exSync);
                                    if (isUsableSyncedList(check, targetDurMs)) {
                                        payload = "@LRC\n" + exSync;
                                    }
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
            if (payload.isEmpty() && !qt.isEmpty()) {
                String[] lrcQueries = !qa.isEmpty()
                    ? new String[]{(qt + " " + qa).trim(), qt}
                    : new String[]{qt};
                String bestSynced = "";
                double bestDiff = Double.MAX_VALUE;
                for (String lq : lrcQueries) {
                    try {
                        String searchUrl = "https://lrclib.net/api/search?q=" + URLEncoder.encode(lq, "UTF-8");
                        byte[] rawResp = httpGetBytes(searchUrl, 512 * 1024);
                        if (rawResp != null) {
                            JSONArray arr = new JSONArray(new String(rawResp, StandardCharsets.UTF_8));
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject item = arr.getJSONObject(i);
                                if (!item.isNull("syncedLyrics")) {
                                    String synced = item.optString("syncedLyrics", "").trim();
                                    if (!synced.isEmpty() && !"null".equals(synced) && synced.contains("[")) {
                                        List<LyricLine> check = parseLrcLines(synced);
                                        if (!isUsableSyncedList(check, targetDurMs)) continue;
                                        double itemDur = item.optDouble("duration", -1d);
                                        double diff = (targetSecs > 0d && itemDur > 0d)
                                            ? Math.abs(targetSecs - itemDur)
                                            : (bestSynced.isEmpty() ? 0d : 9999d);
                                        if (bestSynced.isEmpty() || diff < bestDiff) {
                                            bestDiff = diff;
                                            bestSynced = synced;
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                    if (!bestSynced.isEmpty() && bestDiff <= 3.5d) break;
                }
                if (!bestSynced.isEmpty()) {
                    payload = "@LRC\n" + bestSynced;
                }
            }

            String plainFound = "";
            if (payload.isEmpty()) {
                plainFound = fetchFromLetrasCom(qt, qa);
            }
            if (payload.isEmpty() && plainFound.isEmpty() && !qt.isEmpty()) {
                String[] lrcQueries = !qa.isEmpty()
                    ? new String[]{(qt + " " + qa).trim(), qt}
                    : new String[]{qt};
                for (String lq : lrcQueries) {
                    if (!plainFound.isEmpty()) break;
                    try {
                        String searchUrl = "https://lrclib.net/api/search?q=" + URLEncoder.encode(lq, "UTF-8");
                        byte[] rawResp = httpGetBytes(searchUrl, 512 * 1024);
                        if (rawResp != null) {
                            JSONArray arr = new JSONArray(new String(rawResp, StandardCharsets.UTF_8));
                            for (int i = 0; i < arr.length(); i++) {
                                String cand = formatLyricsText(arr.getJSONObject(i));
                                if (!cand.isEmpty()) {
                                    plainFound = cand;
                                    break;
                                }
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
            if (payload.isEmpty() && plainFound.isEmpty() && !qt.isEmpty() && !qa.isEmpty()) {
                try {
                    String ovhUrl = "https://api.lyrics.ovh/v1/"
                        + URLEncoder.encode(qa, "UTF-8").replace("+", "%20")
                        + "/" + URLEncoder.encode(qt, "UTF-8").replace("+", "%20");
                    byte[] ovhResp = httpGetBytes(ovhUrl, 512 * 1024);
                    if (ovhResp != null) {
                        JSONObject obj = new JSONObject(new String(ovhResp, StandardCharsets.UTF_8));
                        String cand = formatLyricsText(obj);
                        if (!cand.isEmpty()) plainFound = cand;
                    }
                } catch (Exception ignored) {}
            }
            if (payload.isEmpty() && !plainFound.isEmpty()) {
                payload = plainFound;
            }

            final String finalPayload = payload;
            if (!finalPayload.isEmpty()) {
                try (FileOutputStream fos = new FileOutputStream(cached)) {
                    fos.write(finalPayload.getBytes(StandardCharsets.UTF_8));
                } catch (Exception ignored) {}
            }
            ui.post(() -> {
                if (currentTrack != null && currentTrack.id == t.id) {
                    if (finalPayload.isEmpty()) {
                        renderLyricsStatus("No se encontró letra para «" + qt + "».");
                    } else {
                        renderLyricsPayload(finalPayload);
                    }
                }
            });
        });
    }

    private void openMp4Library() {
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_MEDIA_VIDEO}, 11);
        }
        mp4LibraryView.setVisibility(View.VISIBLE);
        populateMp4Library();
        applyPalette();
    }

    private void openOnlineSearchBeta() {
        onlineSearchView.setVisibility(View.VISIBLE);
        applyPalette();
        if (onlineResultsBox != null && onlineResultsBox.getChildCount() == 0) {
            runOnlineMusicSearch("");
        }
    }

    private void closeOnlineSearchBeta() {
        if (onlineSearchView != null) {
            onlineSearchView.setVisibility(View.GONE);
        }
    }

    private void runOnlineMusicSearch(final String query) {
        if (onlineResultsBox == null) return;
        Palette p = palettes[themeIdx];
        onlineResultsBox.removeAllViews();
        TextView loading = new TextView(this);
        loading.setText(query.isEmpty() ? "Cargando populares (Beta)..." : "Buscando «" + query + "»...");
        loading.setTextColor(p.muted);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        loading.setPadding(dp(8), dp(18), dp(8), dp(12));
        onlineResultsBox.addView(loading);

        netPool.execute(() -> {
            List<OnlineTrack> audiusHits = new ArrayList<>();
            List<OnlineTrack> catalogHits = new ArrayList<>();
            try {
                String endpoint = query.isEmpty()
                    ? "https://api.audius.co/v1/tracks/trending?limit=15&app_name=OndaPlayer"
                    : "https://api.audius.co/v1/tracks/search?limit=25&app_name=OndaPlayer&query="
                        + URLEncoder.encode(query, "UTF-8");
                byte[] resp = httpGetBytes(endpoint, 1024 * 1024);
                if (resp != null) {
                    JSONObject obj = new JSONObject(new String(resp, StandardCharsets.UTF_8));
                    JSONArray data = obj.optJSONArray("data");
                    if (data != null) {
                        for (int i = 0; i < data.length(); i++) {
                            JSONObject item = data.getJSONObject(i);
                            String id = item.optString("id", "").trim();
                            String title = item.optString("title", "").trim();
                            if (id.isEmpty() || title.isEmpty()) continue;
                            JSONObject user = item.optJSONObject("user");
                            String artist = user != null ? user.optString("name", "Artista").trim() : "Artista";
                            int dur = item.optInt("duration", 0);
                            long plays = item.optLong("play_count", 0L);
                            audiusHits.add(new OnlineTrack(id, title, artist, dur, plays, ""));
                        }
                    }
                }
            } catch (Exception ignored) {}

            // Rank by real popularity (play_count) so original popular uploads surface above random low-play covers
            if (!query.isEmpty() && audiusHits.size() > 1) {
                java.util.Collections.sort(audiusHits, (a, b) -> Long.compare(b.playCount, a.playCount));
            }
            if (audiusHits.size() > 10) {
                audiusHits = new ArrayList<>(audiusHits.subList(0, 10));
            }

            // Also surface exact official releases from iTunes catalog with link-out (non-DRM-circumventing)
            if (!query.isEmpty()) {
                try {
                    String itUrl = "https://itunes.apple.com/search?media=music&entity=song&limit=6&term="
                        + URLEncoder.encode(query, "UTF-8");
                    byte[] itResp = httpGetBytes(itUrl, 512 * 1024);
                    if (itResp != null) {
                        JSONObject obj = new JSONObject(new String(itResp, StandardCharsets.UTF_8));
                        JSONArray results = obj.optJSONArray("results");
                        if (results != null) {
                            for (int i = 0; i < results.length(); i++) {
                                JSONObject it = results.getJSONObject(i);
                                String title = it.optString("trackName", "").trim();
                                String artist = it.optString("artistName", "").trim();
                                String viewUrl = it.optString("trackViewUrl", "").trim();
                                int durSecs = Math.max(0, it.optInt("trackTimeMillis", 0) / 1000);
                                if (!title.isEmpty() && !viewUrl.isEmpty() && !"null".equals(viewUrl)) {
                                    catalogHits.add(new OnlineTrack("", title, artist, durSecs, 0L, viewUrl));
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }

            final List<OnlineTrack> combined = new ArrayList<>();
            combined.addAll(catalogHits);
            combined.addAll(audiusHits);

            ui.post(() -> {
                if (onlineResultsBox == null) return;
                onlineResultsBox.removeAllViews();
                Palette pal = palettes[themeIdx];
                if (combined.isEmpty()) {
                    TextView none = new TextView(this);
                    none.setText("Sin resultados para esta búsqueda. Prueba con otro título o artista.");
                    none.setTextColor(pal.muted);
                    none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                    none.setPadding(dp(8), dp(18), dp(8), dp(12));
                    onlineResultsBox.addView(none);
                    return;
                }
                for (final OnlineTrack ot : combined) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14), dp(12), dp(12), dp(12));
                    row.setBackground(pill(pal.s1, 16));

                    LinearLayout meta = new LinearLayout(this);
                    meta.setOrientation(LinearLayout.VERTICAL);
                    meta.setPadding(0, 0, dp(10), 0);
                    TextView tTv = new TextView(this);
                    tTv.setText(ot.title);
                    tTv.setTextColor(pal.on);
                    tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    tTv.setTypeface(Typeface.DEFAULT_BOLD);
                    tTv.setSingleLine(true);
                    tTv.setEllipsize(TextUtils.TruncateAt.END);
                    meta.addView(tTv);

                    boolean isExternal = !ot.externalUrl.isEmpty();
                    String tag = isExternal ? "Oficial" : "Audius MP3";
                    String sub = ot.durationSecs > 0
                        ? (ot.artist + " · " + tag + " · " + fmt(ot.durationSecs * 1000L))
                        : (ot.artist + " · " + tag);
                    TextView aTv = new TextView(this);
                    aTv.setText(sub);
                    aTv.setTextColor(pal.muted);
                    aTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    aTv.setSingleLine(true);
                    aTv.setEllipsize(TextUtils.TruncateAt.END);
                    meta.addView(aTv);
                    row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    final TextView actionBtn = makePillBtn(isExternal ? "Abrir" : "Descargar", 12, 7, 11f);
                    if (isExternal) {
                        actionBtn.setTextColor(pal.primary);
                        actionBtn.setBackground(pill(pal.container, 99));
                        actionBtn.setOnClickListener(v -> {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(ot.externalUrl)));
                            } catch (Exception ignored) {}
                        });
                    } else {
                        actionBtn.setTextColor(pal.onPrimary);
                        actionBtn.setBackground(pill(pal.primary, 99));
                        actionBtn.setOnClickListener(v -> downloadOnlineTrack(ot, actionBtn));
                    }
                    row.addView(actionBtn);

                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.setMargins(0, 0, 0, dp(8));
                    onlineResultsBox.addView(row, rLp);
                }
            });
        });
    }

    private void openDrawerMenu() {
        if (drawerBackdrop == null || drawerPanel == null) return;
        applyPalette();
        drawerBackdrop.setVisibility(View.VISIBLE);
        drawerPanel.setTranslationX(-dp(270));
        drawerPanel.animate().translationX(0f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
    }

    private void closeDrawerMenu() {
        if (drawerBackdrop == null || drawerPanel == null) return;
        drawerPanel.animate().translationX(-dp(270)).setDuration(180).withEndAction(() -> {
            drawerBackdrop.setVisibility(View.GONE);
            drawerPanel.setTranslationX(0f);
        }).start();
    }

    private void showChangelogModal() {
        if (changelogOverlay == null) return;
        if (prefs != null) {
            prefs.edit().putString("seen_changelog_ver", "Definitive Update").apply();
        }
        applyPalette();
        changelogOverlay.setVisibility(View.VISIBLE);
    }

    private void closeChangelogModal() {
        if (changelogOverlay != null) {
            changelogOverlay.setVisibility(View.GONE);
        }
    }

    private void downloadOnlineTrack(final OnlineTrack ot, final TextView btn) {
        if (ot == null || btn == null) return;
        btn.setEnabled(false);
        btn.setText("Bajando...");
        netPool.execute(() -> {
            boolean ok = false;
            try {
                String encId = URLEncoder.encode(ot.id, "UTF-8");
                String[] candidates = new String[]{
                    "https://api.audius.co/v1/tracks/" + encId + "/download?app_name=OndaPlayer",
                    "https://api.audius.co/v1/tracks/" + encId + "/stream?app_name=OndaPlayer"
                };
                byte[] audioBytes = null;
                for (String u : candidates) {
                    byte[] attempt = httpGetBytes(u, 45 * 1024 * 1024);
                    if (attempt != null && attempt.length > 8192) {
                        audioBytes = attempt;
                        break;
                    }
                }
                if (audioBytes != null) {
                    String safeBase = (ot.artist + " - " + ot.title)
                        .replaceAll("[^\\p{L}\\p{N} ._\\-]+", " ")
                        .replaceAll("\\s+", " ")
                        .trim();
                    if (safeBase.length() > 76) safeBase = safeBase.substring(0, 76).trim();
                    if (safeBase.isEmpty()) safeBase = "onda_" + ot.id;
                    String fileName = safeBase + ".mp3";

                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            ContentValues cv = new ContentValues();
                            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                            cv.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg");
                            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Onda");
                            cv.put(MediaStore.Audio.Media.IS_MUSIC, 1);
                            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
                            Uri inserted = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                            if (inserted != null) {
                                try (java.io.OutputStream os = getContentResolver().openOutputStream(inserted)) {
                                    if (os != null) {
                                        os.write(audioBytes);
                                        os.flush();
                                        ok = true;
                                    }
                                }
                                ContentValues doneCv = new ContentValues();
                                doneCv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                                getContentResolver().update(inserted, doneCv, null, null);
                                if (ok) {
                                    ui.postDelayed(this::loadDeviceMusic, 350);
                                }
                            }
                        } catch (Exception ignored) {
                            ok = false;
                        }
                    }

                    if (!ok) {
                        File dir = getExternalFilesDir(Environment.DIRECTORY_MUSIC);
                        if (dir == null) dir = getFilesDir();
                        File sub = new File(dir, "Kyoto");
                        if (!sub.exists()) sub.mkdirs();
                        File outFile = new File(sub, fileName);
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            fos.write(audioBytes);
                        }
                        ok = outFile.exists() && outFile.length() > 8192;
                        if (ok) {
                            MediaScannerConnection.scanFile(
                                this,
                                new String[]{outFile.getAbsolutePath()},
                                new String[]{"audio/mpeg"},
                                (path, scannedUri) -> ui.postDelayed(this::loadDeviceMusic, 400)
                            );
                        }
                    }
                }
            } catch (Exception ignored) {}
            final boolean done = ok;
            ui.post(() -> {
                btn.setText(done ? "Guardada" : "No disponible");
                btn.setEnabled(!done);
            });
        });
    }

    private void closeMp4Library() {
        if (mp4LibraryView != null) {
            mp4LibraryView.setVisibility(View.GONE);
        }
    }

    private void populateMp4Library() {
        if (mp4ListBox == null) return;
        mp4ListBox.removeAllViews();
        Palette p = palettes[themeIdx];
        List<VideoItem> videos = new ArrayList<>();
        try {
            Uri uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            String[] proj = new String[]{
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION
            };
            try (Cursor c = getContentResolver().query(uri, proj, null, null, MediaStore.Video.Media.DATE_MODIFIED + " DESC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        long dur = c.getLong(2);
                        if (name == null || name.trim().isEmpty()) name = "Video #" + id;
                        Uri itemUri = ContentUris.withAppendedId(uri, id);
                        videos.add(new VideoItem(itemUri, name, dur));
                    }
                }
            }
        } catch (Exception ignored) {}

        if (videos.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No se encontraron videos todavía. Pulsa «Elegir MP4» arriba para abrir cualquier archivo.");
            empty.setTextColor(p.muted);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            empty.setPadding(dp(8), dp(24), dp(8), dp(12));
            mp4ListBox.addView(empty);
            return;
        }
        for (VideoItem item : videos) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackground(pill(p.s1, 16));

            TextView badge = makePillBtn("MP4", 8, 5, 10f);
            badge.setTextColor(p.onPrimary);
            badge.setBackground(pill(p.primary, 10));
            row.addView(badge);

            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.VERTICAL);
            meta.setPadding(dp(12), 0, dp(8), 0);
            TextView titleTv = new TextView(this);
            titleTv.setText(item.title);
            titleTv.setTextColor(p.on);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(titleTv);
            if (item.durationMs > 0) {
                TextView durTv = new TextView(this);
                durTv.setText(fmt(item.durationMs));
                durTv.setTextColor(p.muted);
                durTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                meta.addView(durTv);
            }
            row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> playMp4Video(item.uri, item.title));

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.setMargins(0, 0, 0, dp(8));
            mp4ListBox.addView(row, rLp);
        }
    }

    private void playMp4Video(Uri uri, String title) {
        if (uri == null || videoPlayerOverlay == null || videoView == null) return;
        if (mp != null && isPlaying) {
            togglePlayPause();
        }
        videoControlsVisible = true;
        if (videoHudTop != null) videoHudTop.setVisibility(View.VISIBLE);
        if (videoHudBottom != null) videoHudBottom.setVisibility(View.VISIBLE);
        if (videoTitleTv != null) videoTitleTv.setText(title == null ? "Video MP4" : title);
        videoPlayerOverlay.setVisibility(View.VISIBLE);
        try {
            videoView.setVideoURI(uri);
            videoView.setOnPreparedListener(player -> {
                videoMediaPlayer = player;
                player.setLooping(false);
                player.setOnSeekCompleteListener(mpSeek -> {
                    videoSeekHoldUntilMs = 0L;
                    ui.post(this::updateVideoPlayerProgress);
                });
                videoSeekHoldUntilMs = 0L;
                videoScrubbing = false;
                applyVideoPlaybackSpeed();
                videoView.start();
                if (videoPlayIcon != null) videoPlayIcon.setIcon(IconView.PAUSE, Color.BLACK);
                PlaybackService.syncNotification(
                    this,
                    title == null ? "Video MP4" : title,
                    "Video local",
                    "Kyoto MP4",
                    "video/mp4",
                    Math.max(0, player.getDuration()),
                    Math.max(0, player.getCurrentPosition()),
                    true,
                    null
                );
                updateVideoPlayerProgress();
            });
            videoView.setOnCompletionListener(player -> {
                if (videoPlayIcon != null) videoPlayIcon.setIcon(IconView.PLAY, Color.BLACK);
            });
        } catch (Exception ignored) {}
    }

    private void renderVideoBarAt(int posMs, int durMs) {
        int safeDur = Math.max(1, durMs);
        int safePos = Math.max(0, Math.min(safeDur, posMs));
        if (videoCurTimeTv != null) videoCurTimeTv.setText(fmt(safePos));
        if (videoTotTimeTv != null) videoTotTimeTv.setText(fmt(safeDur));
        if (videoProgFill != null && videoProgFill.getParent() instanceof View) {
            int fullW = ((View) videoProgFill.getParent()).getWidth();
            if (fullW > 0) {
                int w = Math.max(0, Math.min(fullW, Math.round((fullW * (float) safePos) / (float) safeDur)));
                ViewGroup.LayoutParams lp = videoProgFill.getLayoutParams();
                if (lp.width != w) {
                    lp.width = w;
                    videoProgFill.setLayoutParams(lp);
                }
                if (videoProgThumb != null) {
                    int thumbHalf = videoProgThumb.getWidth() > 0 ? (videoProgThumb.getWidth() / 2) : dp(7);
                    float tx = Math.max(0f, Math.min(fullW - thumbHalf * 2f, w - thumbHalf));
                    videoProgThumb.setTranslationX(tx);
                }
            }
        }
    }

    private void updateVideoPlayerProgress() {
        if (videoPlayerOverlay == null || videoPlayerOverlay.getVisibility() != View.VISIBLE || videoView == null) {
            return;
        }
        if (videoScrubbing) return;
        try {
            int dur = Math.max(1, videoView.getDuration());
            if (System.currentTimeMillis() < videoSeekHoldUntilMs) {
                renderVideoBarAt(videoSeekTargetMs, dur);
                return;
            }
            int pos = Math.max(0, videoView.getCurrentPosition());
            renderVideoBarAt(pos, dur);
        } catch (Exception ignored) {}
    }

    private void applyVideoPlaybackSpeed() {
        if (videoMediaPlayer == null || Build.VERSION.SDK_INT < 23) return;
        try {
            PlaybackParams pp = videoMediaPlayer.getPlaybackParams();
            pp.setSpeed(videoSpeed);
            videoMediaPlayer.setPlaybackParams(pp);
        } catch (Exception ignored) {}
    }

    private void seekVideoExact(int targetMs, int durMs) {
        int clamped = Math.max(0, Math.min(Math.max(1, durMs), targetMs));
        videoSeekTargetMs = clamped;
        videoSeekHoldUntilMs = System.currentTimeMillis() + 1400L;
        renderVideoBarAt(clamped, durMs);
        try {
            if (videoMediaPlayer != null && Build.VERSION.SDK_INT >= 26) {
                videoMediaPlayer.seekTo((long) clamped, MediaPlayer.SEEK_CLOSEST);
            } else if (videoView != null) {
                videoView.seekTo(clamped);
            }
        } catch (Exception ignored) {
            try { if (videoView != null) videoView.seekTo(clamped); } catch (Exception ignored2) {}
        }
    }

    private void closeVideoPlayer() {
        videoMediaPlayer = null;
        try {
            if (videoView != null) videoView.stopPlayback();
        } catch (Exception ignored) {}
        if (videoPlayerOverlay != null) videoPlayerOverlay.setVisibility(View.GONE);
    }

    private void toggleLyricsPanel() {
        if (lyricsPanel.getVisibility() == View.VISIBLE) {
            lyricsPanel.animate().cancel();
            lyricsPanel.animate()
                .translationY(dp(44))
                .alpha(0f)
                .setDuration(200)
                .withEndAction(() -> {
                    lyricsPanel.setVisibility(View.GONE);
                    lyricsPanel.setTranslationY(0f);
                    lyricsPanel.setAlpha(1f);
                    applyPalette();
                }).start();
        } else {
            lastUserLyricTouchMs = 0L;
            lyricsPanel.animate().cancel();
            lyricsPanel.setVisibility(View.VISIBLE);
            lyricsPanel.setTranslationY(dp(44));
            lyricsPanel.setAlpha(0f);
            lyricsPanel.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(240)
                .setInterpolator(new DecelerateInterpolator())
                .start();
            applyPalette();
            if (currentTrack != null) {
                loadLyricsForTrack(currentTrack);
            }
        }
    }

    private long lastBackExitMs = 0L;
    @SuppressWarnings("deprecation")
    @Override

    public void onBackPressed() {
        if (eqOverlay != null && eqOverlay.getVisibility() == View.VISIBLE) {
            eqOverlay.setVisibility(View.GONE);
            return;
        }
        if (changelogOverlay != null && changelogOverlay.getVisibility() == View.VISIBLE) {
            closeChangelogModal();
            return;
        }
        if (drawerBackdrop != null && drawerBackdrop.getVisibility() == View.VISIBLE) {
            closeDrawerMenu();
            return;
        }
        if (videoPlayerOverlay != null && videoPlayerOverlay.getVisibility() == View.VISIBLE) {
            closeVideoPlayer();
            return;
        }
        if (mp4LibraryView != null && mp4LibraryView.getVisibility() == View.VISIBLE) {
            closeMp4Library();
            return;
        }
        if (onlineSearchView != null && onlineSearchView.getVisibility() == View.VISIBLE) {
            closeOnlineSearchBeta();
            return;
        }
        if (lyricsPanel != null && lyricsPanel.getVisibility() == View.VISIBLE) {
            toggleLyricsPanel();
            return;
        }
        if (playerView != null && playerView.getVisibility() == View.VISIBLE) {
            closePlayerScreen();
            return;
        }
        if (settingsView != null && settingsView.getVisibility() == View.VISIBLE) {
            closeSettingsScreen();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackExitMs > 2000L) {
            lastBackExitMs = now;
            Toast.makeText(this, tr("Pulsa atrás otra vez para salir", "Press back again to exit"), Toast.LENGTH_SHORT).show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingMediaIntent(intent);
    }

    private void handleIncomingMediaIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri data = intent.getData();
        if (data == null) return;
        String mime = intent.getType();
        if (mime == null) {
            try { mime = getContentResolver().getType(data); } catch (Exception ignored) {}
        }
        String lowerPath = data.toString().toLowerCase(Locale.ROOT);
        String name = data.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) name = "Archivo multimedia";
        if ((mime != null && mime.startsWith("video/")) || lowerPath.endsWith(".mp4") || lowerPath.endsWith(".mkv") || lowerPath.endsWith(".webm")) {
            final String vTitle = name;
            ui.post(() -> playMp4Video(data, vTitle));
        } else {
            Track extTrack = new Track();
            extTrack.id = Math.abs((long) data.toString().hashCode()) + 900000000L;
            extTrack.uri = data;
            extTrack.filePath = data.toString();
            extTrack.folderKey = "ext";
            extTrack.folderLabel = "Externo";
            extTrack.title = name.replaceFirst("(?i)\\.(mp3|m4a|flac|ogg|wav|aac)$", "");
            extTrack.artist = "Archivo MP3";
            extTrack.album = "Kyoto";
            extTrack.durationMs = 0L;
            ui.post(() -> playTrack(extTrack, true));
        }
    }

    private void pushMediaNotification() {
        if (currentTrack == null) return;
        Bitmap art = thumbCache.get(currentTrack.id);
        if (art == null) art = fullArtCache.get(currentTrack.id);
        long dur = currentTrack.durationMs;
        long pos = 0L;
        try {
            if (mp != null) {
                int d = mp.getDuration();
                if (d > 0) dur = d;
                pos = Math.max(0, mp.getCurrentPosition());
            }
        } catch (Exception ignored) {}
        PlaybackService.syncNotification(
            this,
            currentTrack.title,
            currentTrack.artist,
            currentTrack.album,
            "audio/mpeg",
            dur,
            pos,
            isPlaying,
            art
        );
    }

    private volatile int playSeq = 0;

    private void playTrack(Track t, boolean openScreen) {
        if (t == null) return;
        final int seq = ++playSeq;
        currentTrack = t;
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        final MediaPlayer oldMp = mp;
        mp = null;
        if (oldMp != null) {
            try { oldMp.setOnCompletionListener(null); } catch (Exception ignored) {}
            try { oldMp.setOnPreparedListener(null); } catch (Exception ignored) {}
            try { oldMp.setOnErrorListener(null); } catch (Exception ignored) {}
            artPool.execute(() -> {
                try { oldMp.stop(); } catch (Exception ignored) {}
                try { oldMp.reset(); } catch (Exception ignored) {}
                try { oldMp.release(); } catch (Exception ignored) {}
            });
        }
        try {
            final MediaPlayer fresh = new MediaPlayer();
            mp = fresh;
            fresh.setDataSource(this, t.uri);
            fresh.setLooping(repeat);
            fresh.setOnErrorListener((player, what, extra) -> true);
            fresh.setOnPreparedListener(player -> {
                if (seq != playSeq || mp != player) {
                    try { player.release(); } catch (Exception ignored) {}
                    return;
                }
                applyPlaybackSpeed();
                applyAudioEqualizer();
                player.setVolume(smoothFade ? 0.05f : 1f, smoothFade ? 0.05f : 1f);
                player.start();
                fadeVolume(player, 0.05f, 1f, null);
                isPlaying = true;
                totTimeTv.setText(fmt(player.getDuration()));
                waveSeek.setMax(Math.max(1, player.getDuration()));
                animateArtState();
                applyPalette();
                pushMediaNotification();
            });
            fresh.setOnCompletionListener(player -> {
                if (seq != playSeq || mp != player || repeat) return;
                int dur = 0;
                int pos = 0;
                try {
                    dur = player.getDuration();
                    pos = player.getCurrentPosition();
                } catch (Exception ignored) {}
                if (dur <= 1500 || pos >= Math.max(500, dur - 1500)) {
                    skipTrack(1);
                }
            });
            fresh.prepareAsync();
        } catch (Exception ignored) {}

        boolean miniWasHidden = (miniBar.getVisibility() != View.VISIBLE);
        View[] textTargets = new View[]{nowTitle, nowArtist, nowAlbum, miniTitle, miniArtist};
        for (View tv : textTargets) {
            tv.animate().cancel();
            tv.setAlpha(0.22f);
            tv.setTranslationY(dp(6));
            tv.animate().alpha(1f).translationY(0f).setDuration(250).setInterpolator(new DecelerateInterpolator()).start();
        }
        bigArtWrap.animate().cancel();
        bigArtWrap.setScaleX(0.92f);
        bigArtWrap.setScaleY(0.92f);
        bigArtWrap.setAlpha(0.35f);
        bigArtWrap.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(280).setInterpolator(new DecelerateInterpolator()).start();

        miniDisc.animate().cancel();
        miniDisc.setScaleX(0.84f);
        miniDisc.setScaleY(0.84f);
        miniDisc.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(new OvershootInterpolator(1.1f)).start();

        nowTitle.setText(t.title);
        nowArtist.setText(t.artist);
        nowAlbum.setText(t.album);
        miniTitle.setText(t.title);
        miniArtist.setText(t.artist);
        bindArt(t, bigArt, bigArtLetter, true);
        bindMiniDisc(t);
        updateOnlineArtBtnLabel();
        if (lyricsPanel.getVisibility() == View.VISIBLE) {
            lyricsPanel.animate().cancel();
            lyricsPanel.setVisibility(View.GONE);
            lyricsPanel.setAlpha(1f);
        }
        if (openScreen) {
            openPlayerScreen();
        } else if (libraryView.getVisibility() == View.VISIBLE) {
            miniBar.setVisibility(View.VISIBLE);
            if (miniWasHidden) {
                miniBar.setAlpha(0f);
                miniBar.setTranslationY(dp(24));
                miniBar.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
            }
        }
        applyPalette();
        if (quickLyricsEnabled && currentTrack != null) {
            loadLyricsForTrack(currentTrack);
        }
    }

    private void togglePlayPause() {
        if (mp == null || currentTrack == null) return;
        try {
            if (mp.isPlaying()) {
                isPlaying = false;
                animateArtState();
                applyPalette();
                pushMediaNotification();
                final MediaPlayer activeMp = mp;
                fadeVolume(activeMp, 1f, 0f, () -> {
                    try {
                        if (!isPlaying && activeMp.isPlaying()) activeMp.pause();
                        activeMp.setVolume(1f, 1f);
                    } catch (Exception ignored) {}
                });
            } else {
                mp.setVolume(smoothFade ? 0.05f : 1f, smoothFade ? 0.05f : 1f);
                mp.start();
                fadeVolume(mp, 0.05f, 1f, null);
                isPlaying = true;
                animateArtState();
                applyPalette();
                pushMediaNotification();
            }
        } catch (Exception ignored) {}
    }

    private void seekDelta(int deltaMs) {
        if (mp == null) return;
        try {
            int next = Math.max(0, Math.min(mp.getDuration(), mp.getCurrentPosition() + deltaMs));
            mp.seekTo(next);
            waveSeek.setProgress(next);
            curTimeTv.setText(fmt(next));
        } catch (Exception ignored) {}
    }

    private void skipTrack(int dir) {
        List<Track> queue = shownTracks.isEmpty() ? allTracks : shownTracks;
        if (queue.isEmpty()) return;
        int idx = 0;
        for (int i = 0; i < queue.size(); i++) {
            if (currentTrack != null && queue.get(i).id == currentTrack.id) { idx = i; break; }
        }
        int nextIdx = (shuffle && queue.size() > 1)
            ? (idx + 1 + rng.nextInt(queue.size() - 1)) % queue.size()
            : (idx + dir + queue.size()) % queue.size();
        playTrack(queue.get(nextIdx), false);
    }

    private void toggleFavorite() {
        if (currentTrack == null) return;
        String key = String.valueOf(currentTrack.id);
        if (favIds.contains(key)) favIds.remove(key);
        else favIds.add(key);
        prefs.edit().putStringSet("favs", new HashSet<>(favIds)).apply();
        filterTracks();
        applyPalette();
    }

    class TrackAdapter extends BaseAdapter {
        public int getCount() { return shownTracks.size(); }
        public Object getItem(int pos) { return shownTracks.get(pos); }
        public long getItemId(int pos) { return shownTracks.get(pos).id; }
        private int resolveSingleActivePos() {
            if (currentTrack == null) return -1;
            String curUri = currentTrack.uri != null ? currentTrack.uri.toString() : "";
            if (!curUri.isEmpty()) {
                for (int i = 0; i < shownTracks.size(); i++) {
                    Track cand = shownTracks.get(i);
                    if (cand.uri != null && curUri.equals(cand.uri.toString())) {
                        return i;
                    }
                }
            }
            if (currentTrack.id > 0L) {
                for (int i = 0; i < shownTracks.size(); i++) {
                    if (shownTracks.get(i).id == currentTrack.id) {
                        return i;
                    }
                }
            }
            return -1;
        }

        public View getView(int pos, View convertView, ViewGroup parent) {
            Palette p = palettes[themeIdx];
            Track t = shownTracks.get(pos);
            boolean active = (pos == resolveSingleActivePos());

            FrameLayout wrapper = new FrameLayout(MainActivity.this);
            wrapper.setPadding(0, dp(libraryStyleModern ? 3 : 1), 0, dp(libraryStyleModern ? 3 : 1));

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (libraryStyleModern) {
                row.setPadding(dp(12), dp(11), dp(12), dp(11));
                int baseColor = active ? p.container : p.s1;
                if (liquidGlassBeta) {
                    GradientDrawable gd = glassSurface(baseColor, 18);
                    if (active) {
                        gd.setStroke(Math.max(2, dp(1)), p.primary);
                    }
                    row.setBackground(gd);
                } else {
                    GradientDrawable gd = pill(customBgBitmap != null ? withAlpha(baseColor, 228) : baseColor, 18);
                    if (active) {
                        gd.setStroke(Math.max(2, dp(1)), p.primary);
                    } else {
                        gd.setStroke(1, withAlpha(p.on, 16));
                    }
                    row.setBackground(gd);
                }
            } else {
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                int baseColor = active ? p.container : p.s2;
                int cardColor = customBgBitmap != null ? withAlpha(baseColor, 224) : baseColor;
                row.setBackground(roundedCardRipple(cardColor, withAlpha(p.primary, 68), 20));
            }

            if (libraryStyleModern) {
                View indicator = new View(MainActivity.this);
                indicator.setBackground(pill(active ? p.primary : Color.TRANSPARENT, 99));
                LinearLayout.LayoutParams indLp = new LinearLayout.LayoutParams(dp(3), dp(active ? 26 : 8));
                indLp.setMargins(0, 0, dp(8), 0);
                row.addView(indicator, indLp);
            }

            int thumbSz = libraryStyleModern ? 54 : 44;
            final int thumbRad = dp(libraryStyleModern ? 15 : 12);
            FrameLayout thumbBox = new FrameLayout(MainActivity.this);
            thumbBox.setBackground(pill(p.s3, libraryStyleModern ? 15 : 12));
            thumbBox.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), thumbRad);
                }
            });
            thumbBox.setClipToOutline(true);
            TextView letter = new TextView(MainActivity.this);
            letter.setGravity(Gravity.CENTER);
            letter.setTextColor(p.primary);
            letter.setTypeface(Typeface.DEFAULT_BOLD);
            thumbBox.addView(letter, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ImageView iv = new ImageView(MainActivity.this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbBox.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            row.addView(thumbBox, new LinearLayout.LayoutParams(dp(thumbSz), dp(thumbSz)));
            bindArt(t, iv, letter, false);

            LinearLayout texts = new LinearLayout(MainActivity.this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(12), 0, dp(10), 0);
            TextView title = new TextView(MainActivity.this);
            title.setText(t.title);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, libraryStyleModern ? 14.5f : 14f);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(active && libraryStyleModern ? p.primary : p.on);
            TextView sub = new TextView(MainActivity.this);
            sub.setText(libraryStyleModern ? t.artist : (t.artist + " · " + fmt(t.durationMs)));
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            sub.setTextColor(p.muted);
            texts.addView(title);
            texts.addView(sub);
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (libraryStyleModern) {
                TextView durBadge = new TextView(MainActivity.this);
                durBadge.setText(active ? "♫ " + fmt(t.durationMs) : fmt(t.durationMs));
                durBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                durBadge.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                durBadge.setTextColor(active ? p.onPrimary : p.muted);
                durBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
                durBadge.setBackground(pill(active ? p.primary : p.s2, 99));
                row.addView(durBadge);
            }
            row.setClickable(false);
            row.setFocusable(false);
            wrapper.setClickable(false);
            wrapper.setFocusable(false);
            wrapper.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            wrapper.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return wrapper;
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        loadDeviceMusic();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        artPool.shutdownNow();
        netPool.shutdownNow();
        if (!isPlaying && mp != null) {
            try { mp.release(); } catch (Exception ignored) {}
            mp = null;
        }
        super.onDestroy();
    }
}
