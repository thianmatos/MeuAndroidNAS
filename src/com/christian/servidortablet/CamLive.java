package com.christian.servidortablet;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;

// Decodifica o video da camera no Dispositivo Android e guarda a foto
// atual (JPEG) de cada canal, para o ao vivo do site local.
public class CamLive {
    private static final Live[] LIVES = new Live[CamRecorder.MAX_CHANNELS];

    public static synchronized byte[] latestJpeg(Context ctx, int channel) {
        Live live = ensure(ctx, channel);
        return live == null ? null : live.jpeg;
    }

    public static String debug(Context ctx, int channel) {
        Live live = ensure(ctx, channel);
        CamRecorder.Session session = CamRecorder.session(channel);
        if (live == null) return "canal sem camera configurada";
        return "gravando=" + session.running + " conectando=" + session.starting
                + " config=" + session.hasConfig + " codec="
                + (session.cfgHevc ? "H.265" : "H.264") + " " + session.cfgW + "x" + session.cfgH
                + " quadrosRecebidos=" + live.framesIn
                + " quadrosDecodificados=" + live.framesOut
                + " jpeg=" + (live.jpeg == null ? "nenhum" : live.jpeg.length + " bytes")
                + (live.error.isEmpty() ? "" : " erro=" + live.error);
    }

    private static synchronized Live ensure(Context ctx, int channel) {
        if (LIVES[channel] != null) return LIVES[channel];
        SharedPreferences prefs = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE);
        String ip = prefs.getString("cam_ch" + channel + "_ip",
                channel == 0 ? prefs.getString("cam_ip", "") : "");
        if (ip == null || ip.isEmpty()) return null;
        String name = prefs.getString("cam_ch" + channel + "_nome", "Camera " + (channel + 1));
        String user = prefs.getString("cam_ch" + channel + "_user", "admin");
        String pass = prefs.getString("cam_ch" + channel + "_pass",
                channel == 0 ? prefs.getString("cam_pass", "") : "");
        String stream = prefs.getString("cam_ch" + channel + "_stream", "onvif2");
        Live live = new Live();
        LIVES[channel] = live;
        CamRecorder.setListener(channel, live);
        CamRecorder.startLive(ctx, channel, name, ip, user, pass, stream);
        return live;
    }

    private static class Live implements CamRecorder.FrameListener {
        volatile byte[] jpeg;
        volatile String error = "";
        volatile long framesIn = 0;
        volatile long framesOut = 0;
        private MediaCodec codec;
        private ImageReader reader;
        private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(60);
        private boolean configured = false;
        private int width;
        private int height;

        @Override
        public synchronized void onConfig(boolean hevc, byte[] vps, byte[] sps, byte[] pps,
                                          int w, int h) {
            if (configured) return;
            configured = true;
            width = w;
            height = h;
            try {
                reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 3);
                HandlerThread thread = new HandlerThread("cam-live");
                thread.start();
                reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                    @Override public void onImageAvailable(ImageReader r) {
                        Image image = r.acquireLatestImage();
                        if (image == null) return;
                        try {
                            jpeg = toJpeg(image);
                            framesOut++;
                        } catch (Exception e) {
                            error = "jpeg: " + e.getMessage();
                        } finally {
                            image.close();
                        }
                    }
                }, new Handler(thread.getLooper()));
                MediaFormat format = MediaFormat.createVideoFormat(
                        hevc ? "video/hevc" : "video/avc", w, h);
                if (hevc) {
                    ByteArrayOutputStream csd = new ByteArrayOutputStream();
                    if (vps != null) csd.write(annexB(vps));
                    if (sps != null) csd.write(annexB(sps));
                    if (pps != null) csd.write(annexB(pps));
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(csd.toByteArray()));
                } else {
                    if (sps != null) format.setByteBuffer("csd-0", ByteBuffer.wrap(annexB(sps)));
                    if (pps != null) format.setByteBuffer("csd-1", ByteBuffer.wrap(annexB(pps)));
                }
                codec = MediaCodec.createDecoderByType(hevc ? "video/hevc" : "video/avc");
                codec.configure(format, reader.getSurface(), null, 0);
                codec.start();
                new Thread(new Runnable() {
                    @Override public void run() { pump(); }
                }).start();
            } catch (Exception e) {
                error = "codec: " + e.getMessage();
            }
        }

        @Override
        public void onFrame(byte[] frame, boolean keyFrame, long ptsUs) {
            framesIn++;
            if (!queue.offer(frame)) {
                queue.poll();
                queue.offer(frame);
            }
        }

        private void pump() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long pts = 0;
            while (true) {
                try {
                    byte[] frame = queue.take();
                    if (codec == null) continue;
                    int inIndex = codec.dequeueInputBuffer(100000);
                    if (inIndex >= 0) {
                        ByteBuffer input = codec.getInputBuffer(inIndex);
                        input.clear();
                        if (frame.length > input.remaining()) continue;
                        input.put(frame);
                        pts += 40000;
                        codec.queueInputBuffer(inIndex, 0, frame.length, pts, 0);
                    }
                    int outIndex;
                    while ((outIndex = codec.dequeueOutputBuffer(info, 0)) >= 0) {
                        codec.releaseOutputBuffer(outIndex, true);
                    }
                } catch (Exception e) {
                    try { Thread.sleep(200); } catch (Exception ignored) {}
                }
            }
        }

        private byte[] toJpeg(Image image) {
            int w = image.getWidth();
            int h = image.getHeight();
            byte[] nv21 = new byte[w * h * 3 / 2];
            Image.Plane[] planes = image.getPlanes();
            ByteBuffer yBuf = planes[0].getBuffer();
            int yRow = planes[0].getRowStride();
            for (int row = 0; row < h; row++) {
                yBuf.position(row * yRow);
                yBuf.get(nv21, row * w, w);
            }
            ByteBuffer uBuf = planes[1].getBuffer();
            ByteBuffer vBuf = planes[2].getBuffer();
            int uvRow = planes[1].getRowStride();
            int uvPixel = planes[1].getPixelStride();
            int pos = w * h;
            for (int row = 0; row < h / 2; row++) {
                for (int col = 0; col < w / 2; col++) {
                    int idx = row * uvRow + col * uvPixel;
                    nv21[pos++] = vBuf.get(idx);
                    nv21[pos++] = uBuf.get(idx);
                }
            }
            YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            yuv.compressToJpeg(new Rect(0, 0, w, h), 70, out);
            return out.toByteArray();
        }

        private static byte[] annexB(byte[] nal) {
            byte[] out = new byte[nal.length + 4];
            out[3] = 1;
            System.arraycopy(nal, 0, out, 4, nal.length);
            return out;
        }
    }
}
