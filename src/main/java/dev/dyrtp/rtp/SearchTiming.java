package dev.dyrtp.rtp;

/**
 * Where the time of one search went. waitMillis is the time between asking for a chunk and getting it, checkMillis the
 * time spent reading blocks; the rest is waiting for the next tick.
 */
public record SearchTiming(int chunkLoads, long waitMillis, long checkMillis, long totalMillis) {
}
