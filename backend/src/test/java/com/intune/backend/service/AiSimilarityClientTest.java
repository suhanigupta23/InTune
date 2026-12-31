package com.intune.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiSimilarityClientTest {

    private static final String URL = "http://localhost:8000/api/similarity";
    private static final String EMBEDDING_URL = "http://localhost:8000/api/embedding";
    private static final String EMBEDDING_SIMILARITY_URL = "http://localhost:8000/api/similarity/embeddings";
    private static final List<String> CANDIDATES = List.of("quiet and tidy", "social and active");

    @Test
    void returnsScoresWhenFastApiRespondsSuccessfully() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenReturn(Map.of("scores", List.of(88.5, 71.2)));

        Optional<List<Double>> result = client(restTemplate).fetchScores("quiet lifestyle", CANDIDATES);

        assertEquals(Optional.of(List.of(88.5, 71.2)), result);
    }

    @Test
    void returnsEmptyResultWhenFastApiIsUnavailable() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenThrow(new ResourceAccessException("Connection refused"));

        assertTrue(client(restTemplate).fetchScores("quiet lifestyle", CANDIDATES).isEmpty());
    }

    @Test
    void returnsEmptyResultWhenFastApiReadTimesOut() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenThrow(new ResourceAccessException("Read timed out", new SocketTimeoutException()));

        assertTrue(client(restTemplate).fetchScores("quiet lifestyle", CANDIDATES).isEmpty());
    }

    @Test
    void returnsEmptyResultWhenFastApiReturnsServerError() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenThrow(HttpServerErrorException.create(
                        org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                        "AI service error",
                        null,
                        null,
                        null));

        assertTrue(client(restTemplate).fetchScores("quiet lifestyle", CANDIDATES).isEmpty());
    }

    @Test
    void returnsEmbeddingWhenFastApiGeneratesOneSuccessfully() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        List<Double> embedding = validEmbedding(0.12);
        when(restTemplate.postForObject(eq(EMBEDDING_URL), any(), eq(Map.class)))
                .thenReturn(Map.of("embedding", embedding));

        assertEquals(Optional.of(embedding), client(restTemplate).fetchEmbedding("quiet lifestyle"));
    }

    @Test
    void returnsScoresFromStoredEmbeddings() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(EMBEDDING_SIMILARITY_URL), any(), eq(Map.class)))
                .thenReturn(Map.of("scores", List.of(88.5, 71.2)));

        List<Double> anchor = validEmbedding(0.12);
        List<Double> firstCandidate = validEmbedding(0.10);
        List<Double> secondCandidate = validEmbedding(0.20);

        assertEquals(
                Optional.of(List.of(88.5, 71.2)),
                client(restTemplate).fetchScoresFromEmbeddings(
                        anchor,
                        List.of(firstCandidate, secondCandidate)));
    }

    @Test
    void sendsPositionAlignedCachedEmbeddingsToHybridSimilarityRequest() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenReturn(Map.of("scores", List.of(88.5, 71.2, 65.0)));

        List<Double> anchor = validEmbedding(0.1);
        List<Double> cachedCandidate = validEmbedding(0.2);
        client(restTemplate).fetchScores(
                "quiet lifestyle",
                List.of("quiet and tidy", "social", "early riser"),
                anchor,
                Arrays.asList(cachedCandidate, null, cachedCandidate));

        org.mockito.ArgumentCaptor<Map> payload = org.mockito.ArgumentCaptor.forClass(Map.class);
        org.mockito.Mockito.verify(restTemplate).postForObject(eq(URL), payload.capture(), eq(Map.class));
        Map captured = payload.getValue();
        assertEquals(anchor, captured.get("anchor_embedding"));
        assertEquals(Arrays.asList(cachedCandidate, null, cachedCandidate), captured.get("candidate_embeddings"));
    }

    @Test
    void rejectsEmbeddingWithWrongDimensionOrNonFiniteValue() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(EMBEDDING_URL), any(), eq(Map.class)))
                .thenReturn(Map.of("embedding", List.of(0.1, Double.NaN)));

        assertTrue(client(restTemplate).fetchEmbedding("quiet lifestyle").isEmpty());
    }

    @Test
    void rejectsNonFiniteSimilarityScores() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForObject(eq(URL), any(), eq(Map.class)))
                .thenReturn(Map.of("scores", List.of(Double.POSITIVE_INFINITY, 71.2)));

        assertTrue(client(restTemplate).fetchScores("quiet lifestyle", CANDIDATES).isEmpty());
    }

    private static List<Double> validEmbedding(double value) {
        List<Double> embedding = new ArrayList<>();
        for (int i = 0; i < AiSimilarityClient.EMBEDDING_DIMENSION; i++) {
            embedding.add(value);
        }
        return embedding;
    }

    private AiSimilarityClient client(RestTemplate restTemplate) {
        return new AiSimilarityClient(
                restTemplate,
                URL,
                EMBEDDING_URL,
                EMBEDDING_SIMILARITY_URL);
    }
}
