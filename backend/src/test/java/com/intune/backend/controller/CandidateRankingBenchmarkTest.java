package com.intune.backend.controller;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Controlled local comparison of the bounded heap against the previous full-sort strategy.
 * The printed timings are not production capacity measurements.
 */
class CandidateRankingBenchmarkTest {

    private static final int CANDIDATE_COUNT = 100_000;
    private static final int TOP_K = 10;
    private static final int WARMUP_ITERATIONS = 5;
    private static final int TIMED_ITERATIONS = 15;

    @Test
    void heapRankingMatchesFullSortAndReportsLocalTiming() {
        // Generate the dataset once; data construction is excluded from both measurements.
        List<AuthController.CandidateResponse> candidates = new ArrayList<>(CANDIDATE_COUNT);
        for (int index = 0; index < CANDIDATE_COUNT; index++) {
            candidates.add(AuthController.CandidateResponse.builder()
                    ._id("candidate-" + index)
                    // Deliberate ties verify that both implementations preserve stable order.
                    .match_score(index % 100)
                    .build());
        }

        List<String> expectedIds = fullSort(candidates, TOP_K).stream()
                .map(AuthController.CandidateResponse::get_id)
                .toList();

        for (int i = 0; i < WARMUP_ITERATIONS; i++) {
            assertSameIds(expectedIds, AuthController.selectTopCandidates(candidates, TOP_K));
            assertSameIds(expectedIds, fullSort(candidates, TOP_K));
        }

        List<Double> heapTimesMicros = new ArrayList<>(TIMED_ITERATIONS);
        List<Double> sortTimesMicros = new ArrayList<>(TIMED_ITERATIONS);
        for (int i = 0; i < TIMED_ITERATIONS; i++) {
            long heapStart = System.nanoTime();
            List<AuthController.CandidateResponse> heapResult =
                    AuthController.selectTopCandidates(candidates, TOP_K);
            long heapNanos = System.nanoTime() - heapStart;

            long sortStart = System.nanoTime();
            List<AuthController.CandidateResponse> sortResult = fullSort(candidates, TOP_K);
            long sortNanos = System.nanoTime() - sortStart;

            assertSameIds(expectedIds, heapResult);
            assertSameIds(expectedIds, sortResult);
            heapTimesMicros.add(heapNanos / 1_000.0);
            sortTimesMicros.add(sortNanos / 1_000.0);
        }

        double heapMedian = median(heapTimesMicros);
        double sortMedian = median(sortTimesMicros);
        double reduction = ((sortMedian - heapMedian) / sortMedian) * 100.0;
        System.out.printf(
                "top-k benchmark: candidates=%d k=%d warmups=%d iterations=%d "
                        + "heap_median_us=%.3f full_sort_median_us=%.3f reduction_percent=%.2f%n",
                candidates.size(), TOP_K, WARMUP_ITERATIONS, TIMED_ITERATIONS,
                heapMedian, sortMedian, reduction);
    }

    private void assertSameIds(
            List<String> expectedIds,
            List<AuthController.CandidateResponse> actual) {
        assertEquals(expectedIds,
                actual.stream().map(AuthController.CandidateResponse::get_id).toList());
    }

    private double median(List<Double> values) {
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        int middle = sorted.size() / 2;
        return sorted.get(middle);
    }

    private List<AuthController.CandidateResponse> fullSort(
            List<AuthController.CandidateResponse> candidates,
            int topK) {
        return candidates.stream()
                .sorted(Comparator.comparingDouble(AuthController.CandidateResponse::getMatch_score).reversed())
                .limit(topK)
                .toList();
    }
}
