package com.upc.computer.controller;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cluster.InternalHttp;
import com.upc.computer.modules.storage.CustomerFiles;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.upc.computer.modules.cluster.InternalHttp.JSON;

/** Single writer for two existing volumes. No database, login session or assistant keys. */
public final class FileServiceMain implements InternalHttp.Routes {
    private final SharedChatPhotos photos;
    private final CustomerFiles files;
    private final Path images;
    private final Path uploads;

    FileServiceMain(Path images, Path uploads) throws IOException {
        this.images = images;
        this.uploads = uploads;
        photos = new SharedChatPhotos(images);
        Files.createDirectories(uploads);
        files = new CustomerFiles(uploads.toString(), "", "");
    }

    record Lookup(long owner, String session, String id) {}

    @Override public Object handle(String path, byte[] body) throws IOException {
        return switch (path) {
            case "/health" -> {
                if (!Files.isWritable(images) || !Files.isWritable(uploads)) throw new IOException();
                yield "ready";
            }
            case "/customer/save" -> files.save(JSON.readValue(body, CustomerFiles.Upload.class));
            case "/customer/read" -> files.read(JSON.readValue(body, String.class));
            case "/photo/save" -> photos.save(JSON.readValue(body, ChatImageMemory.Photo.class));
            case "/photo/read" -> {
                var lookup = JSON.readValue(body, Lookup.class);
                yield photos.read(lookup.owner(), lookup.session(), lookup.id());
            }
            default -> throw new BusinessException(404, "Unknown file operation");
        };
    }

    public static void main(String[] args) throws IOException {
        var env = System.getenv();
        var address = new InetSocketAddress(env.getOrDefault("SERVICE_BIND", "127.0.0.1"), 8097);
        var routes = new FileServiceMain(Path.of(env.get("MES_SHARED_IMAGE_DIR")), Path.of(env.get("MES_UPLOAD_DIR")));
        var server = new InternalHttp.Server(address, env.get("MES_FILES_TOKEN"), 20 * 1024 * 1024, 2, routes);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
    }
}
