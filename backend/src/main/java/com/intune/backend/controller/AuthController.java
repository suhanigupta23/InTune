package com.intune.backend.controller;

import com.intune.backend.model.Match;
import com.intune.backend.model.User;
import com.intune.backend.dto.SafeUserResponse;
import com.intune.backend.repository.MatchRepository;
import com.intune.backend.repository.UserRepository;
import com.intune.backend.security.JwtTokenProvider;
import com.intune.backend.service.AiSimilarityClient;
import com.intune.backend.service.VerhoeffChecksumValidator;
import com.intune.backend.service.UserEmbeddingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private AiSimilarityClient aiSimilarityClient;

    @Autowired
    private UserEmbeddingService userEmbeddingService;

    @Autowired
    private VerhoeffChecksumValidator verhoeffChecksumValidator;

    @Value("${matching.top-k}")
    private int matchingTopK;

    // DTOs using Lombok for clean, readable code
    @Data
    public static class RegisterRequest {
        @NotBlank(message = "Name is required")
        @Size(max = 100, message = "Name must be at most 100 characters")
        private String name;

        @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        @Size(max = 254, message = "Email must be at most 254 characters")
        private String email;

        @Pattern(
                regexp = "^$|\\+?[0-9][0-9 ()-]{6,19}$",
                message = "Phone number format is invalid")
        private String phone;

        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        private String password;

        @Size(max = 30, message = "Gender must be at most 30 characters")
        private String gender;

        @Size(max = 20, message = "Masked Aadhaar must be at most 20 characters")
        private String maskedAadhaar;

        @NotBlank(message = "Aadhaar number is required")
        @Pattern(regexp = "^\\d{12}$", message = "Aadhaar number must contain exactly 12 digits")
        private String aadhaarNumber;
    }

    @Data
    public static class LoginRequest {
        @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        @Size(max = 254, message = "Email must be at most 254 characters")
        private String email;

        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        private String password;
    }

    @Data
    public static class ProfileRequest {
        @NotBlank(message = "Vibe text is required")
        @Size(max = 2_000, message = "Vibe text must be at most 2,000 characters")
        private String vibeText;
    }

    @Data
    public static class LikeRequest {
        @NotBlank(message = "Candidate ID is required")
        @Pattern(regexp = "^[a-fA-F0-9]{24}$", message = "Candidate ID format is invalid")
        private String candidateId;
        private boolean like;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CandidateResponse {
        private String _id;
        private String anonymousId;
        private String vibeText;
        private String avatarSeed;
        private double match_score;
        private boolean isNewMatch;
    }

    private SafeUserResponse toSafeUserResponse(User user) {
        return SafeUserResponse.builder()
                ._id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .anonymousId(user.getAnonymousId())
                .gender(user.getGender())
                .isVerified(user.isVerified())
                .vibeText(user.getVibeText())
                .avatarSeed(user.getAvatarSeed())
                .build();
    }

    // Helper to generate anonymous ID
    private String generateAnon() {
        String[] adjectives = {"Sky", "Moon", "Star", "Sun", "River", "Cloud"};
        String word = adjectives[(int) (Math.random() * adjectives.length)];
        int num = (int) (100 + Math.random() * 900); // 100-999
        return word + "_" + num;
    }

    private String hashAadhaar(String aadhaar) {
        if (aadhaar == null || aadhaar.trim().isEmpty()) return null;
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(aadhaar.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 initialization error", e);
        }
    }

    @PostMapping("/register")
    public ResponseEntity<?> registerUser(@Valid @RequestBody RegisterRequest request) {
        if (userRepository.findByEmail(request.getEmail()).isPresent()) {
            return ResponseEntity.badRequest().body(Map.of("msg", "Account already exists with this email address"));
        }

        if (request.getPhone() != null && !request.getPhone().isEmpty()) {
            if (userRepository.findByPhone(request.getPhone()).isPresent()) {
                return ResponseEntity.badRequest().body(Map.of("msg", "Account already exists with this phone number"));
            }
        }

        String aadhHash = null;
        boolean documentNumberValidated = verhoeffChecksumValidator.isValid(request.getAadhaarNumber());
        if (request.getAadhaarNumber() != null && !request.getAadhaarNumber().trim().isEmpty()) {
            aadhHash = hashAadhaar(request.getAadhaarNumber());
            if (userRepository.findByAadhaarHash(aadhHash).isPresent()) {
                return ResponseEntity.badRequest().body(Map.of("msg", "An account is already verified with this Aadhaar number"));
            }
        }

        String avatarSeed = UUID.randomUUID().toString().substring(0, 7);

        User user = User.builder()
                .name(request.getName())
                .email(request.getEmail())
                .phone(request.getPhone())
                .password(passwordEncoder.encode(request.getPassword()))
                .anonymousId(generateAnon())
                .gender(request.getGender())
                .isVerified(documentNumberValidated)
                .maskedAadhaar(request.getMaskedAadhaar())
                .aadhaarHash(aadhHash)
                .avatarSeed(avatarSeed)
                .createdAt(new Date())
                .updatedAt(new Date())
                .build();

        userRepository.save(user);

        String token = tokenProvider.generateToken(user.getId());

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "_id", user.getId(),
                "name", user.getName(),
                "email", user.getEmail(),
                "anonymousId", user.getAnonymousId(),
                "token", token
        ));
    }

    @PostMapping("/login")
    public ResponseEntity<?> loginUser(@Valid @RequestBody LoginRequest request) {
        Optional<User> userOpt = userRepository.findByEmail(request.getEmail());
        if (userOpt.isEmpty() || !passwordEncoder.matches(request.getPassword(), userOpt.get().getPassword())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("msg", "Invalid credentials"));
        }

        User user = userOpt.get();
        String token = tokenProvider.generateToken(user.getId());

        return ResponseEntity.ok(Map.of(
                "_id", user.getId(),
                "name", user.getName(),
                "email", user.getEmail(),
                "anonymousId", user.getAnonymousId(),
                "token", token
        ));
    }

    @GetMapping("/me")
    public ResponseEntity<?> getMe() {
        User user = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return ResponseEntity.ok(toSafeUserResponse(user));
    }

    @PutMapping("/profile")
    public ResponseEntity<?> updateProfile(@Valid @RequestBody ProfileRequest request) {
        User currentUser = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        
        Optional<User> userOpt = userRepository.findById(currentUser.getId());
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("msg", "User not found"));
        }

        User user = userOpt.get();
        user.setVibeText(request.getVibeText());
        user.setUpdatedAt(new Date());
        userEmbeddingService.refreshEmbedding(user);
        userRepository.save(user);

        return ResponseEntity.ok(toSafeUserResponse(user));
    }

    @GetMapping("/candidates")
    public ResponseEntity<?> getCandidates() {
        User currentUser = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();

        // Let MongoDB exclude the current user and ineligible profiles before returning documents.
        List<User> candidates = userRepository.findVerifiedCandidatesExcluding(currentUser.getId());

        if (candidates.isEmpty()) {
            return ResponseEntity.ok(Collections.emptyList());
        }

        // Gather all candidate vibe texts
        List<String> candidateVibes = candidates.stream()
                .map(c -> c.getVibeText() != null && !c.getVibeText().isEmpty() ? c.getVibeText() : "No vibe details provided.")
                .collect(Collectors.toList());

        List<Double> scores = new ArrayList<>();
        boolean success = false;

        boolean hasCurrentEmbedding = userEmbeddingService.hasCurrentEmbedding(currentUser);
        boolean allCandidatesHaveCompatibleEmbeddings = hasCurrentEmbedding
                && candidates.stream().allMatch(userEmbeddingService::hasCurrentEmbedding);

        if (allCandidatesHaveCompatibleEmbeddings) {
            List<List<Double>> candidateEmbeddings = candidates.stream()
                    .map(User::getEmbedding)
                    .collect(Collectors.toList());
            Optional<List<Double>> aiScores = aiSimilarityClient.fetchScoresFromEmbeddings(
                    currentUser.getEmbedding(),
                    candidateEmbeddings);
            if (aiScores.isPresent()) {
                scores.addAll(aiScores.get());
                success = true;
            }
        } else if (currentUser.getVibeText() != null && !currentUser.getVibeText().trim().isEmpty()) {
            // Reuse compatible candidate vectors and let FastAPI batch-encode only missing ones.
            boolean anyCandidateEmbedding = candidates.stream()
                    .anyMatch(userEmbeddingService::hasCurrentEmbedding);
            Optional<List<Double>> aiScores;
            if (!hasCurrentEmbedding && !anyCandidateEmbedding) {
                // Preserve the original text-only contract when no reusable vector exists.
                aiScores = aiSimilarityClient.fetchScores(currentUser.getVibeText(), candidateVibes);
            } else {
                List<List<Double>> alignedCandidateEmbeddings = candidates.stream()
                        .map(candidate -> userEmbeddingService.hasCurrentEmbedding(candidate)
                                ? candidate.getEmbedding()
                                : null)
                        .collect(Collectors.toList());
                aiScores = aiSimilarityClient.fetchScores(
                        currentUser.getVibeText(),
                        candidateVibes,
                        hasCurrentEmbedding ? currentUser.getEmbedding() : null,
                        alignedCandidateEmbeddings);
            }
            if (aiScores.isPresent()) {
                scores.addAll(aiScores.get());
                success = true;
            }
        }

        // Fallback calculations if SBERT fails/is offline
        if (!success) {
            for (User cand : candidates) {
                scores.add(calculateFallbackSimilarity(currentUser.getVibeText(), cand.getVibeText()));
            }
        }

        // Build responses
        List<CandidateResponse> responseList = new ArrayList<>();
        long oneDayAgoMs = System.currentTimeMillis() - (24 * 60 * 60 * 1000L); // 24 hours threshold

        for (int i = 0; i < candidates.size(); i++) {
            User cand = candidates.get(i);
            double score = scores.get(i);
            
            // Check if user is newly registered (within last 24h) and highly compatible (score >= 80%)
            boolean isNewMatch = false;
            if (cand.getCreatedAt() != null && cand.getCreatedAt().getTime() > oneDayAgoMs) {
                if (score >= 80.0) {
                    isNewMatch = true;
                }
            }

            responseList.add(CandidateResponse.builder()
                    ._id(cand.getId())
                    .anonymousId(cand.getAnonymousId())
                    .vibeText(cand.getVibeText())
                    .avatarSeed(cand.getAvatarSeed())
                    .match_score(score)
                    .isNewMatch(isNewMatch)
                    .build());
        }

        return ResponseEntity.ok(selectTopCandidates(responseList, matchingTopK));
    }

    static List<CandidateResponse> selectTopCandidates(
            List<CandidateResponse> candidates,
            int topK) {
        if (topK <= 0) {
            return Collections.emptyList();
        }

        Comparator<RankedCandidate> worstFirst = (left, right) -> {
            int scoreComparison = Double.compare(
                    left.candidate().getMatch_score(),
                    right.candidate().getMatch_score());
            return scoreComparison != 0
                    ? scoreComparison
                    : Integer.compare(right.index(), left.index());
        };
        Comparator<RankedCandidate> bestFirst = (left, right) -> {
            int scoreComparison = Double.compare(
                    right.candidate().getMatch_score(),
                    left.candidate().getMatch_score());
            return scoreComparison != 0
                    ? scoreComparison
                    : Integer.compare(left.index(), right.index());
        };

        PriorityQueue<RankedCandidate> topCandidates = new PriorityQueue<>(worstFirst);
        for (int index = 0; index < candidates.size(); index++) {
            RankedCandidate candidate = new RankedCandidate(index, candidates.get(index));
            if (topCandidates.size() < topK) {
                topCandidates.offer(candidate);
            } else if (bestFirst.compare(candidate, topCandidates.peek()) < 0) {
                topCandidates.poll();
                topCandidates.offer(candidate);
            }
        }

        return topCandidates.stream()
                .sorted(bestFirst)
                .map(RankedCandidate::candidate)
                .collect(Collectors.toList());
    }

    private record RankedCandidate(int index, CandidateResponse candidate) {
    }

    @PostMapping("/like")
    public ResponseEntity<?> likeCandidate(@Valid @RequestBody LikeRequest request) {
        User currentUser = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        String userA = currentUser.getId();
        String userB = request.getCandidateId();

        if (userA.equals(userB)) {
            return ResponseEntity.badRequest().body(Map.of("msg", "You cannot like yourself"));
        }

        Optional<User> candidateOpt = userRepository.findById(userB);
        if (candidateOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("msg", "Candidate not found"));
        }

        if (!candidateOpt.get().isVerified()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("msg", "Candidate is not eligible for matching"));
        }

        // Maintain consistent alphabetical sorting for unique matches table compound index
        String firstUser = userA.compareTo(userB) < 0 ? userA : userB;
        String secondUser = userA.compareTo(userB) < 0 ? userB : userA;

        Optional<Match> matchOpt = matchRepository.findByUserAAndUserB(firstUser, secondUser);
        Match match;

        if (matchOpt.isEmpty()) {
            match = Match.builder()
                    .userA(firstUser)
                    .userB(secondUser)
                    .userALiked(userA.equals(firstUser) ? request.isLike() : false)
                    .userBLiked(userA.equals(secondUser) ? request.isLike() : false)
                    .status("pending")
                    .createdAt(new Date())
                    .updatedAt(new Date())
                    .build();
        } else {
            match = matchOpt.get();
            if (userA.equals(firstUser)) match.setUserALiked(request.isLike());
            if (userA.equals(secondUser)) match.setUserBLiked(request.isLike());

            match.setStatus(match.isUserALiked() && match.isUserBLiked() ? "matched" : "pending");
            match.setUpdatedAt(new Date());
        }

        matchRepository.save(match);

        return ResponseEntity.ok(Map.of(
                "matchStatus", match.getStatus(),
                "isMatch", match.getStatus().equals("matched")
        ));
    }

    @GetMapping("/matches")
    public ResponseEntity<?> getMatches() {
        User currentUser = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        String userId = currentUser.getId();

        List<Match> matches = matchRepository.findConfirmedMatchesForUser(userId);

        List<Map<String, Object>> resultList = new ArrayList<>();
        for (Match match : matches) {
            String otherUserId = match.getUserA().equals(userId) ? match.getUserB() : match.getUserA();
            Optional<User> otherUserOpt = userRepository.findById(otherUserId);
            if (otherUserOpt.isPresent()) {
                User otherUser = otherUserOpt.get();
                resultList.add(Map.of(
                        "_id", otherUser.getId(),
                        "name", otherUser.getName(),
                        "email", otherUser.getEmail(),
                        "anonymousId", otherUser.getAnonymousId(),
                        "avatarSeed", otherUser.getAvatarSeed() != null ? otherUser.getAvatarSeed() : "",
                        "status", match.getStatus()
                ));
            }
        }

        return ResponseEntity.ok(resultList);
    }

    // Jaccard similarity fallback calculation mapped to [55, 98] range
    private double calculateFallbackSimilarity(String text1, String text2) {
        if (text1 == null || text2 == null || text1.trim().isEmpty() || text2.trim().isEmpty()) {
            return 50.0;
        }

        Set<String> words1 = new HashSet<>(Arrays.asList(text1.toLowerCase().split("\\W+")));
        Set<String> words2 = new HashSet<>(Arrays.asList(text2.toLowerCase().split("\\W+")));

        Set<String> intersection = new HashSet<>(words1);
        intersection.retainAll(words2);

        Set<String> union = new HashSet<>(words1);
        union.addAll(words2);

        if (union.isEmpty()) return 50.0;

        double jaccard = (double) intersection.size() / union.size();
        return 55.0 + (jaccard * 43.0);
    }
}
