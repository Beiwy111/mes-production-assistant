package com.upc.computer.modules.cache;
import com.upc.computer.modules.observability.TeachingLog;
import com.fasterxml.jackson.databind.*;
import java.util.function.Supplier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
public class ProductionReferenceCache {
    private final ReferenceRevisionStore versions;private final ReferenceCacheBackend cache;private final ObjectMapper json;
    private final AtomicLong hits=new AtomicLong(),misses=new AtomicLong(),loads=new AtomicLong(),fallbacks=new AtomicLong();
    public ProductionReferenceCache(ReferenceRevisionStore versions,ReferenceCacheBackend cache,ObjectMapper json){this.versions=versions;this.cache=cache;this.json=json;}
    public enum Outcome { HIT, MISS, FALLBACK, BYPASS, PENDING }
    public record Read<T>(T value, Outcome outcome, String keyId) {}

    public <T>T get(String scope,String type,JavaType valueType,Supplier<T> load){
        long start=System.nanoTime();
        var read=lookup(scope,type,valueType,load);
        TeachingLog.LOG.info("[MES][Memcached] 生产基础资料 状态={} 缓存标识={} 耗时={} ms",read.outcome(),read.keyId(),TeachingLog.ms(start));
        return read.value();
    }

    // The outcome belongs to this lookup only. Global counters may change on concurrent requests.
    public <T> Read<T> lookup(String scope, String type, JavaType valueType, Supplier<T> load) {
        if (ReferenceRevisionStore.dirty()) {
            loads.incrementAndGet();
            return new Read<>(load.get(), Outcome.BYPASS, "");
        }
        long revision = ReferenceReadContext.generation(versions::current);
        final String digest;
        try {
            byte[] input = (scope + "|" + type + "|" + revision).getBytes(StandardCharsets.UTF_8);
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        String key = "mes:training:v1:production-reference:" + digest;
        String id = digest.substring(0, 12);
        boolean readFailed = false;
        try {
            byte[] bytes = cache.get(key);
            if (bytes != null) {
                T parsed = json.readValue(bytes, valueType);
                if (parsed != null) {
                    hits.incrementAndGet();
                    return new Read<>(parsed, Outcome.HIT, id);
                }
            }
        } catch (java.io.IOException unavailable) {
            fallbacks.incrementAndGet();
            readFailed = true;
        }
        misses.incrementAndGet();
        loads.incrementAndGet();
        T value = load.get();
        try {
            byte[] encoded = json.writeValueAsBytes(value);
            versions.register(key, revision);
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() {
                            try { cache.set(key, encoded, 300); }
                            catch (java.io.IOException unavailable) { fallbacks.incrementAndGet(); }
                        }
                    });
                return new Read<>(value, Outcome.PENDING, id);
            }
            cache.set(key, encoded, 300);
            return new Read<>(value, readFailed ? Outcome.FALLBACK : Outcome.MISS, id);
        } catch (Exception unavailable) {
            fallbacks.incrementAndGet();
            return new Read<>(value, Outcome.FALLBACK, id);
        }
    }
    public Map<String,Long> stats(){return Map.of("hits",hits.get(),"misses",misses.get(),"contentLoads",loads.get(),"fallbacks",fallbacks.get());}
}
