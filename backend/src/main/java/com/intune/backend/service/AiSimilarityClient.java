package com.intune.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.HashMap;

@Service
public class AiSimilarityClient {

    public static final int EMBEDDING_DIMENSION = 384;

    private final RestTemplate restTemplate;
    private final String similarityUrl;
    private final String embeddingUrl;
    private final String embeddingSimilarityUrl;

    public AiSimilarityClient(
            RestTemplate aiRestTemplate,
            @Value("${ai.similarity.url}") String similarityUrl,
            @Value("${ai.embedding.url}") String embeddingUrl,
            @Value("${ai.embedding.similarity.url}") String embeddingSimilarityUrl) {
        this.restTemplate = aiRestTemplate;
        this.similarityUrl = similarityUrl;
        this.embeddingUrl = embeddingUrl;
        this.embeddingSimilarityUrl = embeddingSimilarityUrl;
    }

    public Optional<List<Double>> fetchScores(String anchor, List<String> candidates) {
        return fetchScores(anchor, candidates, null, null);
    }

    public Optional<List<Double>> fetchScores(
            String anchor,
            List<String> candidates,
            List<Double> anchorEmbedding,
            List<List<Double>> candidateEmbeddings) {
        if (anchorEmbedding != null && !isValidEmbedding(anchorEmbedding)) {
            return Optional.empty();
        }
        if (candidateEmbeddings != null
                && (candidateEmbeddings.size() != candidates.size()
                || candidateEmbeddings.stream().anyMatch(
                embedding -> embedding != null && !isValidEmbedding(embedding)))) {
            return Optional.empty();
        }

        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("anchor", anchor);
            payload.put("candidates", candidates);
            if (anchorEmbedding != null) {
                payload.put("anchor_embedding", anchorEmbedding);
            }
            if (candidateEmbeddings != null) {
                payload.put("candidate_embeddings", candidateEmbeddings);
            }
            Map<String, Object> response = restTemplate.postForObject(similarityUrl, payload, Map.class);

            if (response == null || !(response.get("scores") instanceof List<?> rawScores)) {
                return Optional.empty();
            }

            List<Double> scores = new ArrayList<>();
            for (Object score : rawScores) {
                if (!(score instanceof Number number)) {
                    return Optional.empty();
                }
                double value = number.doubleValue();
                if (!Double.isFinite(value)) {
                    return Optional.empty();
                }
                scores.add(value);
            }

            if (scores.size() != candidates.size()) {
                return Optional.empty();
            }

            return Optional.of(scores);
        } catch (RestClientException | ClassCastException exception) {
            return Optional.empty();
        }
    }

    public Optional<List<Double>> fetchEmbedding(String text) {
        try {
            Map<String, Object> response = restTemplate.postForObject(
                    embeddingUrl,
                    Map.of("text", text),
                    Map.class);

            if (response == null || !(response.get("embedding") instanceof List<?> rawEmbedding)) {
                return Optional.empty();
            }

            List<Double> embedding = new ArrayList<>();
            for (Object rawValue : rawEmbedding) {
                if (!(rawValue instanceof Number number)) {
                    return Optional.empty();
                }
                double value = number.doubleValue();
                if (!Double.isFinite(value)) {
                    return Optional.empty();
                }
                embedding.add(value);
            }

            return isValidEmbedding(embedding) ? Optional.of(embedding) : Optional.empty();
        } catch (RestClientException | ClassCastException exception) {
            return Optional.empty();
        }
    }

    public Optional<List<Double>> fetchScoresFromEmbeddings(
            List<Double> anchorEmbedding,
            List<List<Double>> candidateEmbeddings) {
        if (!isValidEmbedding(anchorEmbedding)
                || candidateEmbeddings == null
                || candidateEmbeddings.stream().anyMatch(embedding -> !isValidEmbedding(embedding))) {
            return Optional.empty();
        }

        try {
            Map<String, Object> payload = Map.of(
                    "anchor_embedding", anchorEmbedding,
                    "candidate_embeddings", candidateEmbeddings
            );
            Map<String, Object> response = restTemplate.postForObject(
                    embeddingSimilarityUrl,
                    payload,
                    Map.class);

            if (response == null || !(response.get("scores") instanceof List<?> rawScores)) {
                return Optional.empty();
            }

            List<Double> scores = new ArrayList<>();
            for (Object score : rawScores) {
                if (!(score instanceof Number number)) {
                    return Optional.empty();
                }
                double value = number.doubleValue();
                if (!Double.isFinite(value)) {
                    return Optional.empty();
                }
                scores.add(value);
            }

            return scores.size() == candidateEmbeddings.size()
                    ? Optional.of(scores)
                    : Optional.empty();
        } catch (RestClientException | ClassCastException exception) {
            return Optional.empty();
        }
    }

    public static boolean isValidEmbedding(List<Double> embedding) {
        return embedding != null
                && embedding.size() == EMBEDDING_DIMENSION
                && embedding.stream().allMatch(value -> value != null && Double.isFinite(value));
    }
}
