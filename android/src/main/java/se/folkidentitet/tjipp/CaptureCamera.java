package se.folkidentitet.tjipp;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** Isolated camera sessions. Only user-triggered front-camera exposures can become enrollment data. */
final class CaptureCamera {
    private static final String FAILURE = "Kameran kunde inte användas. Stäng andra kameraappar och försök igen.";
    private static final String ABORTED = "Fotograferingen avbröts.";
    private final Activity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean scanning;
    private String scanned;
    private DocumentType document;
    private DocumentScan.Fields candidate;
    private final Runnable timeout = () -> finish(scanning ? "Tiden gick ut. Skanna koden igen." : "Tiden gick ut. Börja om i jämnt ljus.");
    private final HandlerThread thread = new HandlerThread("TjippCapture");
    private final List<byte[]> frames = new ArrayList<>(3);
    private final AtomicBoolean shutter = new AtomicBoolean();
    private final AtomicBoolean rendering = new AtomicBoolean();
    private BiConsumer<List<byte[]>,String> completion;
    private List<String> order;
    private Dialog dialog;
    private ImageView preview;
    private Button take;
    private TextView instruction;
    private Handler worker;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private volatile boolean closed;
    private int sensor;
    private long readyAt;
    private long lastRender;
    private int[] pixels, previewPixels;

    CaptureCamera(Activity activity) { host = activity; }

    void scanDocument(DocumentType type, BiConsumer<DocumentScan.Fields,String> callback) {
        scanning = true;
        document = type;
        start(null,(frames,error) -> callback.accept(error==null ? candidate : null,error));
    }

    void scan(BiConsumer<String,String> callback) {
        scanning = true;
        start(null, (frames, error) -> callback.accept(scanned, error));
    }

    void start(List<String> poses, BiConsumer<List<byte[]>,String> callback) {
        if (closed || completion != null || callback == null) throw new IllegalStateException();
        completion = callback;
        if (!scanning && !CaptureFrame.validOrder(poses)) {
            finish("Ogiltig ordning för fotograferingen. Börja om.");
            return;
        }
        if (host.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish("Ge appen kameraåtkomst och försök igen.");
            return;
        }
        if (!scanning) order = new ArrayList<>(poses);
        try {
            showGuide();
            main.postDelayed(timeout, 45000);
            CameraManager manager = host.getSystemService(CameraManager.class);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                if (!Integer.valueOf(scanning ? CameraCharacteristics.LENS_FACING_BACK : CameraCharacteristics.LENS_FACING_FRONT)
                        .equals(info.get(CameraCharacteristics.LENS_FACING))) continue;
                StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) continue;
                Size size = chooseSize(map.getOutputSizes(ImageFormat.YUV_420_888));
                if (size == null) continue;
                sensor = info.get(CameraCharacteristics.SENSOR_ORIENTATION);
                pixels = new int[size.getWidth() * size.getHeight()];
                if (!scanning && Math.max(size.getWidth(), size.getHeight()) > 800) {
                    previewPixels = new int[(size.getWidth()/2) * (size.getHeight()/2)];
                }
                thread.start();
                worker = new Handler(thread.getLooper());
                reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
                reader.setOnImageAvailableListener(this::read, worker);
                manager.openCamera(id, state, main);
                return;
            }
            finish(scanning ? "Den bakre kameran kan inte användas." : "Telefonen saknar en främre kamera med stöd för bildformatet.");
        } catch (CameraAccessException | RuntimeException error) {
            finish(FAILURE);
        }
    }

    private Size chooseSize(Size[] sizes) {
        if (sizes == null) return null;
        Size best = null;
        long diff = Long.MAX_VALUE;
        for (Size size : sizes) {
            int w = size.getWidth(), h = size.getHeight();
            if (Math.min(w,h) < 240 || Math.max(w,h) > (document==null ? 1280 : 1920)) continue;
            long score = Math.abs((long) w * h - (document==null ? 1280*720 : 1920*1080));
            if (score < diff) { best = size; diff = score; }
        }
        return best;
    }

    private final CameraDevice.StateCallback state = new CameraDevice.StateCallback() {
        @Override public void onOpened(CameraDevice camera) {
            if (closed) { camera.close(); return; }
            device = camera;
            try {
                camera.createCaptureSession(Collections.singletonList(reader.getSurface()), configured, main);
            } catch (CameraAccessException | RuntimeException error) {
                finish(FAILURE);
            }
        }
        @Override public void onDisconnected(CameraDevice camera) {
            camera.close();
            finish("Kontakten med kameran bröts.");
        }
        @Override public void onError(CameraDevice camera, int code) {
            camera.close();
            finish(FAILURE);
        }
    };

    private final CameraCaptureSession.StateCallback configured = new CameraCaptureSession.StateCallback() {
        @Override public void onConfigured(CameraCaptureSession active) {
            if (closed) { active.close(); return; }
            session = active;
            try {
                CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                request.addTarget(reader.getSurface());
                active.setRepeatingRequest(request.build(), null, main);
            } catch (CameraAccessException | RuntimeException error) {
                finish(FAILURE);
            }
        }
        @Override public void onConfigureFailed(CameraCaptureSession active) {
            active.close();
            finish(FAILURE);
        }
    };

    private void read(ImageReader source) {
        if (closed) return;
        try (Image image = source.acquireLatestImage()) {
            if (image == null || closed || rendering.get()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastRender < 100 && !shutter.get()) return;
            lastRender = now;
            boolean requested = !scanning && shutter.getAndSet(false);
            int angle = CaptureFrame.rotation(sensor, host.getWindowManager().getDefaultDisplay().getRotation());
            if (scanning) angle = (sensor + 360 - 90 * host.getWindowManager().getDefaultDisplay().getRotation()) % 360;
            // Sample only the preview on high-resolution cameras to reduce memory churn.
            int sample = requested || previewPixels == null ? 1 : 2;
            int[] buffer = sample == 1 ? pixels : previewPixels;
            int width = image.getWidth()/sample, height = image.getHeight()/sample;
            Image.Plane[] p = image.getPlanes();
            CaptureFrame.convert(buffer, width, height, angle, sample, p[0].getBuffer(), p[0].getRowStride(),
                    p[1].getBuffer(), p[2].getBuffer(), p[1].getRowStride(), p[1].getPixelStride());
            if (closed) return;
            Bitmap bitmap = Bitmap.createBitmap(buffer, angle % 180 == 0 ? width : height,
                    angle % 180 == 0 ? height : width, Bitmap.Config.ARGB_8888);
            DocumentScan.Fields fields = document==null ? null :
                DocumentScan.read(document,buffer,bitmap.getWidth(),bitmap.getHeight());
            String found = scanning && document==null ? WalletQR.read(buffer, bitmap.getWidth(), bitmap.getHeight()) : null;
            byte[] data = requested ? encode(bitmap) : null;
            rendering.set(true);
            main.post(() -> {
                rendering.set(false);
                if (closed || host.isDestroyed() || host.isFinishing() || !dialog.isShowing()) {
                    if (data != null) Arrays.fill(data, (byte) 0);
                    bitmap.recycle();
                    if (!closed) finish(ABORTED);
                    return;
                }
                preview.setImageBitmap(bitmap);
                if (document!=null) {
                    // Only prefill after two consecutive frames produce the same checked fields.
                    if (fields!=null && fields.equals(candidate)) { finish(null); return; }
                    candidate=fields;
                    return;
                }
                if (scanning) {
                    if (found != null && !found.isEmpty()) { scanned = found; finish(null); }
                    else if (found != null) instruction.setText(R.string.invalid_qr);
                    return;
                }
                if (data != null) {
                    for (byte[] previous : frames) {
                        if (Arrays.equals(previous, data)) {
                            Arrays.fill(data, (byte)0);
                            finish("Kameran gav samma bild två gånger. Börja om.");
                            return;
                        }
                    }
                    frames.add(data);
                    if (frames.size() == 3) { finish(null); return; }
                    updatePrompt();
                }
                take.setEnabled(!shutter.get() && SystemClock.elapsedRealtime() >= readyAt);
            });
        } catch (RuntimeException error) {
            main.post(() -> finish(FAILURE));
        }
    }

    private static final class JpegBuffer extends ByteArrayOutputStream {
        JpegBuffer() { super(2_000_000); }
        void clear() { Arrays.fill(buf, (byte) 0); }
    }

    private static byte[] encode(Bitmap bitmap) {
        JpegBuffer jpeg = new JpegBuffer();
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, jpeg)
                    || jpeg.size() == 0 || jpeg.size() > 2_000_000) throw new IllegalStateException();
            return jpeg.toByteArray();
        } finally {
            jpeg.clear();
        }
    }

    private void showGuide() {
        dialog = new Dialog(host, android.R.style.Theme_Material_Light_NoActionBar);
        Window window = dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(d -> finish(ABORTED));
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xff102528);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int margin = Math.round(12 * host.getResources().getDisplayMetrics().density);
        layout.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(margin + i.getSystemWindowInsetLeft(), margin + i.getSystemWindowInsetTop(),
                    margin + i.getSystemWindowInsetRight(), margin + i.getSystemWindowInsetBottom());
            return i;
        });
        instruction = new TextView(host);
        instruction.setTextColor(Color.WHITE);
        instruction.setGravity(Gravity.CENTER);
        instruction.setTextSize(20);
        instruction.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(instruction);
        preview = new ImageView(host) {
            final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                if (getDrawable() == null) return;
                float scale = Math.min((float)getWidth()/getDrawable().getIntrinsicWidth(),
                        (float)getHeight()/getDrawable().getIntrinsicHeight());
                float radius = scale * Math.min(getDrawable().getIntrinsicWidth() * .30f,
                        getDrawable().getIntrinsicHeight() * .32f);
                float x = getWidth() / 2f, y = getHeight() / 2f;
                border.setColor(Color.WHITE);
                border.setStyle(Paint.Style.STROKE);
                border.setStrokeWidth(Math.max(2, margin/6f));
                if (document!=null) {
                    int w=getDrawable().getIntrinsicWidth(), h=getDrawable().getIntrinsicHeight();
                    float dx=w*scale/2, dy=DocumentScan.bandHeight(w,h)*scale/2;
                    canvas.drawRect(x-dx,y-dy,x+dx,y+dy,border);
                    return;
                }
                if (scanning) {
                    float half = scale * Math.min(getDrawable().getIntrinsicWidth(),
                            getDrawable().getIntrinsicHeight()) * WalletQR.TARGET / 2;
                    canvas.drawRoundRect(x-half, y-half, x+half, y+half, margin, margin, border);
                    return;
                }
                canvas.drawOval(x-radius, y-radius*1.27f, x+radius, y+radius*1.27f, border);
            }
        };
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (!scanning) preview.setScaleX(-1);
        layout.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = new TextView(host);
        hint.setTextColor(Color.WHITE);
        hint.setGravity(Gravity.CENTER);
        hint.setText(document!=null ? R.string.document_hint : scanning ? R.string.scan_hint : R.string.guide);
        layout.addView(hint);
        LinearLayout controls = new LinearLayout(host);
        Button cancel = new Button(host);
        cancel.setText(R.string.abort);
        cancel.setOnClickListener(v -> finish(ABORTED));
        controls.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1));
        take = new Button(host);
        take.setText(R.string.shutter);
        take.setEnabled(false);
        take.setOnClickListener(v -> {
            take.setEnabled(false);
            shutter.set(true);
        });
        if (!scanning) controls.addView(take, new LinearLayout.LayoutParams(0, -2, 1));
        layout.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        dialog.setContentView(layout);
        if (document!=null) instruction.setText(document==DocumentType.NATIONAL_ID
            ? R.string.card_title : R.string.passport_title);
        else if (scanning) instruction.setText(R.string.scan_title);
        else updatePrompt();
        dialog.show();
        window.setLayout(-1, -1);
    }

    private void updatePrompt() {
        String pose = order.get(frames.size());
        String title = "front".equals(pose) ? "Titta rakt mot kameran" :
                "right".equals(pose) ? "Vrid huvudet lite åt höger" : "Vrid huvudet lite åt vänster";
        instruction.setText(host.getString(R.string.pose,frames.size()+1,title));
        readyAt = SystemClock.elapsedRealtime() + 500;
    }

    void cancel() {
        completion = null;
        finish(ABORTED);
    }

    private void finish(String error) {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        if (session != null) session.close();
        if (device != null) device.close();
        if (worker != null) worker.post(() -> {
            if (reader != null) reader.close();
            Arrays.fill(pixels, 0);
            if (previewPixels != null) Arrays.fill(previewPixels, 0);
            pixels = previewPixels = null;
            thread.quitSafely();
        });
        if (preview != null) preview.setImageDrawable(null);
        if (dialog != null) dialog.dismiss();
        BiConsumer<List<byte[]>,String> callback = completion;
        completion = null;
        if (error != null) {
            for (byte[] frame : frames) Arrays.fill(frame, (byte)0);
            frames.clear();
        }
        if (callback != null) callback.accept(error == null ? frames : null, error);
    }
}
