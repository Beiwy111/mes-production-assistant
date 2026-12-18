package com.upc.computer.modules.cache;
import java.io.IOException;
public interface ReferenceCacheBackend {
    byte[] get(String key)throws IOException;
    void set(String key,byte[] value,int ttlSeconds)throws IOException;
    void delete(String key)throws IOException;
}
