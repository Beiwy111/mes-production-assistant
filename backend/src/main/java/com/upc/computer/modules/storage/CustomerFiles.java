package com.upc.computer.modules.storage;

import com.upc.computer.common.BusinessException;
import com.upc.computer.modules.cluster.InternalHttp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;

@Component
public class CustomerFiles {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private final InternalHttp remote;
    private final Path directory;

    public CustomerFiles(@Value("${file.upload.root-path:D:/upload/file/}") String root,
                         @Value("${MES_FILES_URL:}") String url,
                         @Value("${MES_FILES_TOKEN:}") String token) {
        directory = Path.of(root).toAbsolutePath().normalize().resolve("customer");
        remote = url.isBlank() ? null : new InternalHttp(url, token, 12);
    }

    public record Upload(String extension, byte[] content) {}

    public String save(Upload upload) throws IOException {
        if (upload.extension() == null || !upload.extension().matches("jpg|jpeg|png|gif|pdf"))
            throw new BusinessException(400, "不支持的文件类型");
        if (upload.content() == null || upload.content().length == 0 || upload.content().length > MAX_BYTES)
            throw new BusinessException(413, "附件为空或超过 10 MB");
        if (remote != null) return remote.post("/customer/save", upload, String.class);

        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Invalid upload directory");
        String name = UUID.randomUUID().toString().replace("-", "") + "." + upload.extension();
        Path temp = Files.createTempFile(directory, "upload-", ".pending");
        try {
            Files.write(temp, upload.content());
            Files.move(temp, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            return name;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public byte[] read(String name) throws IOException {
        if (name == null || !name.matches("[a-f0-9]{32}[.](jpg|jpeg|png|gif|pdf)"))
            throw new BusinessException(400, "非法文件");
        if (remote != null) return remote.post("/customer/read", name, byte[].class);
        Path file = directory.resolve(name);
        if (Files.isSymbolicLink(directory) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new BusinessException(404, "文件不存在");
        if (Files.size(file) > MAX_BYTES) throw new BusinessException(413, "文件过大");
        return Files.readAllBytes(file);
    }
}
