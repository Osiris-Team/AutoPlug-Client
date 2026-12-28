package com.osiris.autoplug.client.network.online.connections;

import com.osiris.autoplug.client.network.online.DefaultConnection;
import com.osiris.autoplug.client.network.online.NettyUtils;
import com.osiris.autoplug.client.tasks.updater.mods.MinecraftMod;
import com.osiris.autoplug.client.tasks.updater.mods.SteamWorkshopMod;
import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.jlib.logger.AL;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.ReplayingDecoder;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * One-shot connection (conType = 9) sending mod update check results and excluded mods to AutoPlug-Web.
 * Mirrors {@link ConPluginsUpdateResult} 1:1.
 */
public class ConModsUpdateResult extends DefaultConnection {
    public static boolean DEBUG = false;

    private final List<SearchResult> searchResults;
    private final List<MinecraftMod> excludedMods;
    private volatile CompletableFuture<Void> transferFuture = new CompletableFuture<>();

    public ConModsUpdateResult(
            List<SearchResult> searchResults,
            List<MinecraftMod> excludedMods
    ) {
        super((byte) 9);
        this.searchResults = searchResults != null ? searchResults : Collections.emptyList();
        this.excludedMods = excludedMods != null ? excludedMods : Collections.emptyList();
        this.isReconnectAllowed = false;
    }

    @Override
    public boolean open() throws Exception {
        if (DEBUG) AL.info("ConModsUpdateResult: Opening one-shot connection. Mods="
                + searchResults.size()
                + ", excludedMods=" + excludedMods.size());

        transferFuture = new CompletableFuture<>();
        boolean opened = super.open();
        if (!opened) {
            return false;
        }

        try {
            transferFuture.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw new Exception(e.getCause());
        } finally {
            close();
        }
        return true;
    }

    @Override
    protected void initConnectionPipeline(SocketChannel ch) {
        if (DEBUG) AL.info("ConModsUpdateResult: Installing response decoder. Channel=" + ch);

        ch.pipeline().addLast(new ReplayingDecoder<Void>() {
            @Override
            protected void decode(
                    ChannelHandlerContext ctx,
                    ByteBuf in,
                    List<Object> outList
            ) {
                long msLeft = in.readLong();

                if (msLeft != 0) {
                    if (DEBUG) AL.info("ConModsUpdateResult: Server cooldown active; closing connection.");
                    Exception cooldownEx = new Exception(
                            "Web cool-down is still active ("
                                    + Math.max(1, (msLeft + 59999) / 60000)
                                    + " minute(s) remaining)."
                    );
                    transferFuture.completeExceptionally(cooldownEx);
                    close();
                    ctx.pipeline().remove(this);
                    return;
                }

                ByteBuf out = ctx.alloc().buffer();
                serializePayload(out, searchResults, excludedMods);

                ctx.writeAndFlush(out).addListener(future -> {
                    if (future.isSuccess()) {
                        if (DEBUG) AL.info("ConModsUpdateResult: Response write succeeded.");
                        transferFuture.complete(null);
                    } else {
                        if (DEBUG) AL.info("ConModsUpdateResult: Response write failed: " + future.cause());
                        transferFuture.completeExceptionally(future.cause());
                    }
                    close();
                });

                ctx.pipeline().remove(this);
            }

            @Override
            public void channelInactive(ChannelHandlerContext ctx) throws Exception {
                if (!transferFuture.isDone()) {
                    transferFuture.completeExceptionally(new IOException("Connection closed before mod results transfer completed."));
                }
                super.channelInactive(ctx);
            }

            @Override
            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                if (DEBUG) AL.info("ConModsUpdateResult: Decoder error; closing connection. Cause=" + cause);
                transferFuture.completeExceptionally(cause);
                close();
            }
        });
    }

    /**
     * Serializes mod search results and excluded mods into the wire buffer.
     * Exposed package-publicly for unit tests.
     */
    public static void serializePayload(ByteBuf out, List<SearchResult> searchResults, List<MinecraftMod> excludedMods) {
        int validCount = 0;
        for (SearchResult r : searchResults) {
            if (r != null && r.mod != null) validCount++;
        }

        out.writeInt(validCount);
        for (SearchResult r : searchResults) {
            if (r == null || r.mod == null) continue;
            MinecraftMod mod = r.mod;
            NettyUtils.writeUTF(out, safeStr(mod.getName()));
            NettyUtils.writeUTF(out, safeStr(mod.getAuthor()));
            NettyUtils.writeUTF(out, safeStr(mod.getVersion()));
            out.writeByte(r.type != null ? r.type.id : SearchResult.Type.API_ERROR.id);
            NettyUtils.writeUTF(out, safeStr(r.getDownloadType()));
            NettyUtils.writeUTF(out, safeStr(r.getLatestVersion()));
            NettyUtils.writeUTF(out, safeStr(r.getDownloadUrl()));
            NettyUtils.writeUTF(out, safeStr(resolveModrinthId(r, mod)));
            NettyUtils.writeUTF(out, safeStr(mod.curseforgeId));
            NettyUtils.writeUTF(out, safeStr(resolveSteamWorkshopId(mod)));
            NettyUtils.writeUTF(out, safeStr(mod.githubRepoName));
            NettyUtils.writeUTF(out, safeStr(mod.githubAssetName));
            NettyUtils.writeUTF(out, safeStr(mod.jenkinsProjectUrl));
            NettyUtils.writeUTF(out, safeStr(mod.jenkinsArtifactName));
        }

        int validExcluded = 0;
        for (MinecraftMod ex : excludedMods) {
            if (ex != null) validExcluded++;
        }
        out.writeInt(validExcluded);
        for (MinecraftMod ex : excludedMods) {
            if (ex == null) continue;
            NettyUtils.writeUTF(out, safeStr(ex.getName()));
            NettyUtils.writeUTF(out, safeStr(ex.getAuthor()));
            NettyUtils.writeUTF(out, safeStr(ex.getVersion()));
        }
    }

    public static String resolveModrinthId(SearchResult r, MinecraftMod mod) {
        if (mod != null && mod.modrinthId != null && !mod.modrinthId.trim().isEmpty()) {
            return mod.modrinthId.trim();
        }
        if (r != null && r.modrinthProjectId != null && !r.modrinthProjectId.trim().isEmpty()) {
            return r.modrinthProjectId.trim();
        }
        return null;
    }

    public static String resolveSteamWorkshopId(MinecraftMod mod) {
        if (mod instanceof SteamWorkshopMod) {
            String pubId = ((SteamWorkshopMod) mod).getPublishedId();
            if (pubId != null && !pubId.trim().isEmpty()) {
                return pubId.trim();
            }
        }
        return null;
    }

    private static String safeStr(String s) {
        return s == null ? "null" : s;
    }
}
