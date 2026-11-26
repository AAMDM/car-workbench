package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Movie;
import android.graphics.Paint;
import android.view.View;

/**
 * v2.74 应用背景层：静态图（Bitmap 采样解码）+ 动图（Movie 逐帧）双模式。
 *
 * - 静图：按屏宽 inSampleSize 采样 + RGB_565，centerCrop 铺满，常驻内存 ~3-4MB；
 * - GIF：Movie 逐帧绘制（framework deprecated 但 Android 11 正常），软件层渲染
 *   （Movie 对硬件画布支持不全），缩放铺满；节拍由 Movie.duration 驱动；
 * - 省电：仅 App 前台播放（setPaused），切后台冻结在当前帧。
 */
public final class BackgroundView extends View {

    private Bitmap bmp;
    private Movie movie;
    private long movieStart;
    private boolean paused = true;
    private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

    public BackgroundView(Context c) {
        super(c);
    }

    /** XML 实例化走此构造（缺失会导致 setContentView 直接 FATAL——v2.21 WaveView 同款教训） */
    public BackgroundView(Context c, android.util.AttributeSet attrs) {
        super(c, attrs);
    }

    /** 设置背景源（null=清除）。gif 按后缀分流；静图在调用线程同步解码（由调用方放后台） */
    public void setSource(String path) {
        bmp = null;
        movie = null;
        if (path != null) {
            if (path.toLowerCase().endsWith(".gif")) {
                try {
                    movie = Movie.decodeFile(path);
                } catch (Throwable t) {
                    movie = null;
                }
            }
            if (movie == null) {
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(path, o);
                    BitmapFactory.Options o2 = new BitmapFactory.Options();
                    o2.inPreferredConfig = Bitmap.Config.RGB_565;
                    int sw = getResources().getDisplayMetrics().widthPixels;
                    int s = 1;
                    while (o.outWidth / (s * 2) >= sw) {
                        s *= 2;
                    }
                    o2.inSampleSize = s;
                    bmp = BitmapFactory.decodeFile(path, o2);
                } catch (Throwable t) {
                    bmp = null;
                }
            }
            // Movie 需软件层渲染
            setLayerType(movie != null ? LAYER_TYPE_SOFTWARE : LAYER_TYPE_NONE, null);
        } else {
            setLayerType(LAYER_TYPE_NONE, null);
        }
        movieStart = 0;
        invalidate();
    }

    /** App 前后台切换：暂停=冻结当前帧，恢复=重新起拍 */
    public void setPaused(boolean p2) {
        paused = p2;
        if (!p2) {
            movieStart = 0;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas cv) {
        if (bmp != null) {
            float sc = Math.max(getWidth() / (float) bmp.getWidth(),
                    getHeight() / (float) bmp.getHeight());
            cv.save();
            cv.scale(sc, sc, getWidth() / 2f, getHeight() / 2f);
            cv.drawBitmap(bmp, (getWidth() - bmp.getWidth()) / 2f,
                    (getHeight() - bmp.getHeight()) / 2f, p);
            cv.restore();
            return;
        }
        if (movie != null) {
            long now = android.os.SystemClock.uptimeMillis();
            if (movieStart == 0) {
                movieStart = now;
            }
            int dur = movie.duration();
            if (dur <= 0) {
                dur = 100;
            }
            movie.setTime((int) ((now - movieStart) % dur));
            float mw = movie.width(), mh = movie.height();
            float sc = Math.max(getWidth() / mw, getHeight() / mh);
            cv.save();
            cv.scale(sc, sc,
                    (getWidth() - mw * sc) / 2f, (getHeight() - mh * sc) / 2f);
            movie.draw(cv, 0, 0, p);
            cv.restore();
            if (!paused) {
                postInvalidateOnAnimation();
            }
        }
    }
}
