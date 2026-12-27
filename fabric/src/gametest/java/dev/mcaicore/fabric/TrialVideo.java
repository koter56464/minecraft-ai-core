package dev.mcaicore.fabric;

/** Optional test framebuffer capture. Never records the desktop. */
final class TrialVideo implements AutoCloseable {
    final java.util.concurrent.ArrayBlockingQueue<byte[]> pool = new java.util.concurrent.ArrayBlockingQueue<>(5);
    record Frame(long ms, long tick, byte[] rgba) {}
    final java.util.concurrent.ArrayBlockingQueue<Frame> frames = new java.util.concurrent.ArrayBlockingQueue<>(8);
    volatile boolean done;
    final Thread writer;
    long last = -1;
    private final java.nio.file.Path out;
    private final WalkTrace trace = Boolean.getBoolean("mcaicore.walk.trace") ? new WalkTrace() : null;

    TrialVideo(String scene) {
        String base = System.getProperty("mcaicore.trial.video");
        if (base == null || base.isBlank()) {
            out = null;
            writer = null;
            return;
        }
        out = java.nio.file.Path.of(base).resolve(scene);
        try {
            java.nio.file.Files.createDirectories(out.getParent());
            java.nio.file.Files.createDirectory(out);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (int i=0;i<5;i++) pool.add(new byte[1280*720*4]);
        writer = Thread.ofPlatform().daemon().start(this::encode);
    }
    void sample(net.minecraft.client.Minecraft mc, long elapsed) {
        if (writer == null || done || last == elapsed) return;
        last = elapsed;
        if (trace != null) trace.record(mc, elapsed);
        var bytes = pool.poll();
        if (bytes == null) return;
        long time = System.currentTimeMillis();
        net.minecraft.client.Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), img -> {
            try(img) {
                if (done) return;
                if (img.getWidth()!=1280 || img.getHeight()!=720) {
                    System.err.println("Unexpected capture size "+img.getWidth()+" "+img.getHeight());
                    return;
                }
                org.lwjgl.system.MemoryUtil.memByteBuffer(img.getPointer(),bytes.length).get(bytes);
                frames.add(new Frame(time,elapsed,bytes));
            }
        });
    }
    void encode() {
        try {
            var cmd = new java.util.ArrayList<>(java.util.List.of(
                "ffmpeg", "-hide_banner", "-nostats", "-n", "-f", "rawvideo",
                "-pix_fmt", "rgba", "-video_size", "1280x720", "-framerate", "20",
                "-i", "pipe:0", "-vf", "scale=1280:720:out_color_matrix=bt709:flags=bicubic,format=yuv420p", "-an", "-c:v",
                "h264_nvenc", "-preset", "p5", "-tune", "hq", "-rc",
                "vbr", "-cq", "18", "-b:v", "2600k", "-maxrate",
                "3000k", "-bufsize", "6800k", "-bf", "2", "-spatial-aq",
                "1", "-temporal-aq", "1", "-g", "40", "-colorspace",
                "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-fps_mode",
                "cfr", "-flush_packets", "1", "-cluster_time_limit", "1000", "-f",
                "matroska"));
            cmd.add(out.resolve("game.mkv").toString());
            var proc = new ProcessBuilder(cmd).redirectError(out.resolve("game.log").toFile()).start();
            try (var pipe = proc.getOutputStream();
                 var info = java.nio.file.Files.newBufferedWriter(out.resolve("capture.csv"))) {
                long start=-1, lastFrame=-1;
                byte[] previous=null;
                var crc = new java.util.zip.CRC32();
                while (!done || !frames.isEmpty()) {
                    var frame=frames.poll(100,java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (frame==null) continue;
                    if(start<0) start=frame.ms();
                    long current=Math.round((frame.ms()-start)/50.0);
                    if(current>lastFrame){
                        while (lastFrame+1<current) {pipe.write(previous); lastFrame++;}
                        pipe.write(frame.rgba());
                        lastFrame=current;
                        crc.reset();crc.update(frame.rgba());
                        info.write(frame.ms()+","+frame.tick()+","+current+","+crc.getValue()+"\n");
                        if(current%20==0)info.flush();
                        if(previous!=null)pool.offer(previous);
                        previous=frame.rgba();
                    } else pool.offer(frame.rgba());
                }
            }
            if (!proc.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly();
        } catch(Exception e) {e.printStackTrace();}
    }
    public void close() {
        if (writer == null) return;
        done=true;
        try { writer.join(12500); } catch(InterruptedException e) {Thread.currentThread().interrupt();}
        if (trace != null) trace.save(out);
    }
}
