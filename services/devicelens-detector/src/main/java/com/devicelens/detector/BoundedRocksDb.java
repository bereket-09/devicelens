package com.devicelens.detector;

import org.apache.kafka.streams.state.RocksDBConfigSetter;
import org.rocksdb.BlockBasedTableConfig;
import org.rocksdb.Cache;
import org.rocksdb.LRUCache;
import org.rocksdb.Options;
import org.rocksdb.WriteBufferManager;

import java.util.Map;

/**
 * Bounds RocksDB memory across all state stores of this instance (one shared block cache and write
 * buffer budget), so tens of millions of subscribers live on disk and not in native memory.
 * Sizes from DEVICELENS_ROCKSDB_CACHE_MB / DEVICELENS_ROCKSDB_WRITE_MB (defaults 128 / 64).
 */
public class BoundedRocksDb implements RocksDBConfigSetter {

    /** One per store (Kafka Streams creates a config setter per store); released in close(). */
    private org.rocksdb.BloomFilter filter;

    private static final long CACHE = Long.parseLong(System.getenv().getOrDefault("DEVICELENS_ROCKSDB_CACHE_MB", "128")) << 20;
    private static final long WRITE = Long.parseLong(System.getenv().getOrDefault("DEVICELENS_ROCKSDB_WRITE_MB", "64")) << 20;
    private static final Cache SHARED_CACHE = new LRUCache(CACHE, -1, false, 0.1);
    private static final WriteBufferManager WBM = new WriteBufferManager(WRITE, SHARED_CACHE);

    @Override
    public void setConfig(String storeName, Options options, Map<String, Object> configs) {
        BlockBasedTableConfig table = (BlockBasedTableConfig) options.tableFormatConfig();
        table.setBlockCache(SHARED_CACHE);
        // point lookups by IMSI/IMEI/MSISDN: a bloom filter skips SST files that cannot hold the key
        filter = new org.rocksdb.BloomFilter(10, false);
        table.setFilterPolicy(filter);
        table.setOptimizeFiltersForMemory(true);
        table.setCacheIndexAndFilterBlocks(true);
        table.setPinTopLevelIndexAndFilter(true);
        options.setWriteBufferManager(WBM);
        options.setMaxWriteBufferNumber(2);
        options.setWriteBufferSize(16L << 20);
        options.setTableFormatConfig(table);
    }

    @Override
    public void close(String storeName, Options options) {
        if (filter != null) {
            filter.close();
        }
        // shared objects live for the process lifetime
    }
}
