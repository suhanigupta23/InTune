"""Controlled local benchmark for the hybrid embedding-reuse path.

This script does not call the deployed service. It loads the same model as
main.py, uses 100 deterministic candidate profiles, and compares:

1. Baseline text path: encode the anchor and all 100 candidate texts.
2. Hybrid path: reuse a persisted anchor and selected candidate vectors, then
   encode only the missing candidate texts in one batch.

Run from ai_service/ after installing requirements.txt:

    python benchmark_matching.py

The output is a local controlled measurement, not a production capacity claim.
"""

import time
from typing import List, Optional

import torch
from sentence_transformers import SentenceTransformer, util


MODEL_NAME = "sentence-transformers/all-MiniLM-L6-v2"
CANDIDATE_COUNT = 100
REPEATS = 3


def score_with_vectors(
    model: SentenceTransformer,
    anchor: str,
    candidates: List[str],
    anchor_embedding: Optional[torch.Tensor] = None,
    cached_embeddings: Optional[List[Optional[torch.Tensor]]] = None,
):
    encoded_text_count = 0

    if anchor_embedding is None:
        anchor_embedding = model.encode(anchor, convert_to_tensor=True)
        encoded_text_count += 1

    if cached_embeddings is None:
        candidate_embeddings = model.encode(candidates, convert_to_tensor=True)
        encoded_text_count += len(candidates)
    else:
        resolved = [None] * len(candidates)
        missing_indices = []
        missing_texts = []
        for index, cached in enumerate(cached_embeddings):
            if cached is None:
                missing_indices.append(index)
                missing_texts.append(candidates[index])
            else:
                resolved[index] = cached

        if missing_texts:
            generated = model.encode(missing_texts, convert_to_tensor=True)
            encoded_text_count += len(missing_texts)
            for generated_index, candidate_index in enumerate(missing_indices):
                resolved[candidate_index] = generated[generated_index]

        candidate_embeddings = torch.stack(resolved)

    scores = util.cos_sim(anchor_embedding, candidate_embeddings)[0]
    return scores, encoded_text_count


def timed(run):
    started = time.perf_counter()
    result = run()
    return result, (time.perf_counter() - started) * 1_000


def main():
    model = SentenceTransformer(MODEL_NAME)
    anchor = "quiet tidy student who studies early and prefers low noise"
    candidates = [
        f"candidate {index}: prefers a {'quiet' if index % 2 else 'social'} tidy home"
        for index in range(CANDIDATE_COUNT)
    ]

    # Materialize the reference vectors once. This setup cost is excluded from
    # the per-request measurements, just like persisted database embeddings.
    reference_anchor = model.encode(anchor, convert_to_tensor=True)
    reference_candidates = model.encode(candidates, convert_to_tensor=True)

    # Warm-up model execution before timing.
    score_with_vectors(model, anchor, candidates)
    score_with_vectors(model, anchor, candidates, reference_anchor, [reference_candidates[0]] + [None] * 99)

    print(f"model={MODEL_NAME}")
    print(f"candidates={CANDIDATE_COUNT}, repeats={REPEATS}")
    print("compatible_percent,baseline_encoded_texts,hybrid_encoded_texts,score_max_abs_diff,baseline_ms,hybrid_ms")

    for compatible_percent in (0, 25, 50, 75, 100):
        compatible_count = CANDIDATE_COUNT * compatible_percent // 100
        cached = [reference_candidates[index] if index < compatible_count else None
                  for index in range(CANDIDATE_COUNT)]
        baseline_times = []
        hybrid_times = []
        baseline_scores = None
        hybrid_scores = None

        for _ in range(REPEATS):
            (baseline_scores, baseline_count), baseline_ms = timed(
                lambda: score_with_vectors(model, anchor, candidates))
            (hybrid_scores, hybrid_count), hybrid_ms = timed(
                lambda: score_with_vectors(
                    model, anchor, candidates, reference_anchor, cached))
            baseline_times.append(baseline_ms)
            hybrid_times.append(hybrid_ms)

        max_difference = torch.max(torch.abs(baseline_scores - hybrid_scores)).item()
        print(
            f"{compatible_percent},{baseline_count},{hybrid_count},"
            f"{max_difference:.8f},{sum(baseline_times) / REPEATS:.3f},"
            f"{sum(hybrid_times) / REPEATS:.3f}"
        )


if __name__ == "__main__":
    main()
