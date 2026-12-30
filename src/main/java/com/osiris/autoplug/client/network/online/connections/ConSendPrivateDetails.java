package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.configs.WebConfig;
import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class ConSendPrivateDetails extends DefaultConnection {
    public float cpuSpeed;
    public float cpuMaxSpeed;
    public byte cpuUsage;
    public float memAvailable;
    public float memUsed;
    public float memTotal;

    public ConSendPrivateDetails() {
        super((byte) 6);
    }

    @Override
    public boolean open() throws Exception {
        boolean enabled;
        synchronized (DefaultConnection.CONFIG_IO_LOCK) {
            enabled = new WebConfig().send_private_details.asBoolean();
        }
        this.disabledInConfig = !enabled;
        if (!enabled) {
            AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' not connected, because not enabled in the web-config.");
            return false;
        }

        super.open();

        float oneGigaByteInBytes = 1073741824.0f;
        float oneGigaHertzInHertz = 1000000000.0f;
        SystemInfo si = new SystemInfo();
        final Channel activeChannel = this.channel;
        final AtomicBoolean sampling = new AtomicBoolean(false);

        // Offload blocking cpu.getSystemCpuLoad(1000) off Netty's shared EventLoop so console/FM never stall for 1s
        ScheduledFuture<?> task = activeChannel.eventLoop().scheduleAtFixedRate(() -> {
            if (!activeChannel.isActive()) return;
            if (!sampling.compareAndSet(false, true)) return;
            DefaultConnection.exec.submit(() -> {
                try {
                    if (!activeChannel.isActive()) return;
                    HardwareAbstractionLayer hal = si.getHardware();
                    CentralProcessor cpu = hal.getProcessor();
                    GlobalMemory memory = hal.getMemory();

                    long currentFrq = 0;
                    int i = 0;
                    if (cpu != null) {
                        for (long frq : cpu.getCurrentFreq()) {
                            currentFrq += frq;
                            i++;
                        }
                        if (i > 0) currentFrq /= i;
                    }

                    float curSpeedVal = 0f;
                    float maxSpeedVal = 0f;
                    byte cpuPctVal = 0;
                    if (cpu != null) {
                        curSpeedVal = currentFrq / oneGigaHertzInHertz;
                        float rawMax = cpu.getMaxFreq() / oneGigaHertzInHertz;
                        maxSpeedVal = Math.max(rawMax, curSpeedVal);
                        cpuPctVal = (byte) Math.round(cpu.getSystemCpuLoad(1000) * 100);
                    }

                    float availVal = 0f;
                    float usedVal = 0f;
                    float totalVal = 0f;
                    if (memory != null) {
                        availVal = memory.getAvailable() / oneGigaByteInBytes;
                        usedVal = (memory.getTotal() - memory.getAvailable()) / oneGigaByteInBytes;
                        totalVal = memory.getTotal() / oneGigaByteInBytes;
                    }

                    if (!activeChannel.isActive()) return;
                    cpuSpeed = curSpeedVal;
                    cpuMaxSpeed = maxSpeedVal;
                    cpuUsage = cpuPctVal;
                    memAvailable = availVal;
                    memUsed = usedVal;
                    memTotal = totalVal;

                    ByteBuf dos = activeChannel.alloc().buffer(21);
                    dos.writeFloat(curSpeedVal);
                    dos.writeFloat(maxSpeedVal);
                    dos.writeByte(cpuPctVal);
                    dos.writeFloat(availVal);
                    dos.writeFloat(usedVal);
                    dos.writeFloat(totalVal);
                    activeChannel.writeAndFlush(dos).addListener(io.netty.channel.ChannelFutureListener.CLOSE_ON_FAILURE);
                } catch (Exception e) {
                    AL.debug(ConSendPrivateDetails.class, "Private details tick failed: " + e.getMessage());
                } finally {
                    sampling.set(false);
                }
            });
        }, 0, 5, TimeUnit.SECONDS);
        activeChannel.closeFuture().addListener(f -> task.cancel(false));

        AL.debug(this.getClass(), "Connection '" + this.getClass().getSimpleName() + "' connected.");
        return true;
    }
}