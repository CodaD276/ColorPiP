package com.local.colorpip.ui;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import com.local.colorpip.R;

/** Baked layers from the editor artwork. Sample by playback time, including seeks. */
final class LakeScene {
    final Bitmap landscape;
    private final Bitmap clouds, birds, sail, waterA, waterB;
    private final Rect birdFrame = new Rect();
    private final RectF flock = new RectF();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    LakeScene(Resources res) {
        landscape = BitmapFactory.decodeResource(res, R.drawable.cp_lake_still);
        clouds = BitmapFactory.decodeResource(res, R.drawable.cp_lake_clouds);
        birds = BitmapFactory.decodeResource(res, R.drawable.cp_lake_birds);
        sail = BitmapFactory.decodeResource(res, R.drawable.cp_lake_sail);
        waterA = BitmapFactory.decodeResource(res, R.drawable.cp_lake_water0);
        waterB = BitmapFactory.decodeResource(res, R.drawable.cp_lake_water1);
    }

    void draw(Canvas canvas, float seconds) {
        float t = seconds - 40;
        canvas.drawBitmap(landscape, 0, 0, paint);
        canvas.drawBitmap(clouds, -132 + 1.55f * t, 36, paint);
        int first = (int)(seconds * 10) % 12 * 64;
        birdFrame.set(0, first, 94, first + 64);
        float x = (486 + t * 11.2f) % 912 - 100;
        float y = 49 + 7 * (float) Math.sin(t * .48);
        flock.set(x, y, x + 94, y + 64);
        canvas.drawBitmap(birds, birdFrame, flock, paint);

        // Opposite currents split the reflected sunlight. The hull and its
        // reflection pivot together around the waterline, independent of the sky.
        float swell = (float) Math.sin(t * 2.15);
        paint.setAlpha(204 + Math.round(51 * swell));
        canvas.drawBitmap(waterA, 378 + 4 * swell, 299, paint);
        paint.setAlpha(204 - Math.round(51 * swell));
        canvas.drawBitmap(waterB, 378 - 5 * swell, 299, paint);
        paint.setAlpha(255);
        canvas.save();
        canvas.translate(285 + 5.5f * t, 348 + 2 * swell);
        canvas.rotate(2.2f * (float) Math.sin(t * 1.62));
        canvas.drawBitmap(sail, -135, -81, paint);
        canvas.restore();
    }
}