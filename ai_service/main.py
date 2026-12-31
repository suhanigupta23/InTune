import os
import math
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
import torch
from sentence_transformers import SentenceTransformer, util
from typing import List, Optional

app = FastAPI(title="InTune SBERT Similarity Service")

# Load SBERT model on startup (approx. 90MB)
model_name = "sentence-transformers/all-MiniLM-L6-v2"
print(f"Loading SBERT model: {model_name}...")
model = SentenceTransformer(model_name)
print("SBERT model loaded successfully!")

class SimilarityRequest(BaseModel):
    anchor: str
    candidates: List[str]
    anchor_embedding: Optional[List[float]] = None
    candidate_embeddings: Optional[List[Optional[List[float]]]] = None

class EmbeddingRequest(BaseModel):
    text: str

class EmbeddingSimilarityRequest(BaseModel):
    anchor_embedding: List[float]
    candidate_embeddings: List[List[float]]

@app.get("/")
def read_root():
    return {"status": "healthy", "model": model_name}

@app.post("/api/embedding")
def generate_embedding(request: EmbeddingRequest):
    if not request.text.strip():
        return {"embedding": []}

    try:
        embedding = model.encode(request.text, convert_to_tensor=False).tolist()
        return {"embedding": embedding, "model": model_name}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Embedding generation failed: {str(e)}")

@app.post("/api/similarity")
def calculate_similarity(request: SimilarityRequest):
    if request.candidate_embeddings is not None:
        if len(request.candidate_embeddings) != len(request.candidates):
            raise HTTPException(status_code=400, detail="Candidate embeddings must align with candidates")
        for embedding in request.candidate_embeddings:
            if embedding is not None and not is_valid_embedding(embedding):
                raise HTTPException(status_code=400, detail="Candidate embedding is invalid")

    if request.anchor_embedding is not None and not is_valid_embedding(request.anchor_embedding):
        raise HTTPException(status_code=400, detail="Anchor embedding is invalid")

    if not request.anchor.strip():
        # If user has no vibe text, return default/neutral compatibility
        return {"scores": [50.0] * len(request.candidates)}

    if not request.candidates:
        return {"scores": []}
    
    try:
        # Encode sentences into high-dimensional vector embeddings
        anchor_embedding = (
            torch.tensor(request.anchor_embedding)
            if request.anchor_embedding is not None
            else model.encode(request.anchor, convert_to_tensor=True)
        )

        candidate_embeddings = build_candidate_embeddings(
            request.candidates,
            request.candidate_embeddings,
        )
        
        # Calculate cosine similarity dot products
        cosine_scores = util.cos_sim(anchor_embedding, candidate_embeddings)[0]
        
        # Scale scores from [-1, 1] to [55, 98] range to fit InTune UX compatibility scaling
        scaled_scores = []
        for score in cosine_scores:
            val = float(score)
            # Clip between -1.0 and 1.0 to prevent domain errors
            val = max(-1.0, min(1.0, val))
            # Shift from [-1, 1] -> [0, 1], then map to [55, 98]
            shifted = (val + 1.0) / 2.0
            ux_score = 55.0 + (shifted * 43.0)
            scaled_scores.append(round(ux_score, 1))
            
        return {"scores": scaled_scores}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"SBERT similarity check failed: {str(e)}")


def is_valid_embedding(embedding: List[float]) -> bool:
    return (
        len(embedding) == 384
        and all(value is not None and math.isfinite(value) for value in embedding)
    )


def build_candidate_embeddings(
    candidates: List[str],
    cached_embeddings: Optional[List[Optional[List[float]]]],
):
    if cached_embeddings is None:
        return model.encode(candidates, convert_to_tensor=True)

    resolved = [None] * len(candidates)
    missing_indices = []
    missing_texts = []

    for index, cached_embedding in enumerate(cached_embeddings):
        if cached_embedding is None:
            missing_indices.append(index)
            missing_texts.append(candidates[index])
        else:
            resolved[index] = torch.tensor(cached_embedding)

    if missing_texts:
        generated_embeddings = model.encode(missing_texts, convert_to_tensor=True)
        for generated_index, candidate_index in enumerate(missing_indices):
            resolved[candidate_index] = generated_embeddings[generated_index]

    return torch.stack(resolved)

@app.post("/api/similarity/embeddings")
def calculate_embedding_similarity(request: EmbeddingSimilarityRequest):
    if not request.anchor_embedding:
        return {"scores": [50.0] * len(request.candidate_embeddings)}

    if not request.candidate_embeddings:
        return {"scores": []}

    try:
        anchor_embedding = torch.tensor(request.anchor_embedding)
        candidate_embeddings = torch.tensor(request.candidate_embeddings)
        cosine_scores = util.cos_sim(anchor_embedding, candidate_embeddings)[0]

        scaled_scores = []
        for score in cosine_scores:
            val = max(-1.0, min(1.0, float(score)))
            shifted = (val + 1.0) / 2.0
            scaled_scores.append(round(55.0 + (shifted * 43.0), 1))

        return {"scores": scaled_scores}
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Embedding similarity check failed: {str(e)}")

if __name__ == "__main__":
    import uvicorn
    port = int(os.environ.get("PORT", 8000))
    uvicorn.run(app, host="0.0.0.0", port=port)
