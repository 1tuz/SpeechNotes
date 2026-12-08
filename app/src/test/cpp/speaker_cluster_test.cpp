#include "../../main/cpp/diarization/speaker_cluster.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <vector>

namespace {
sc_config baseConfig() {
    sc_config config{};
    config.embedding_dim = 2;
    config.similarity_threshold = 0.80f;
    config.min_duration_ms = 700;
    config.min_quality = 0.40f;
    config.profile_learning_rate = 0.35f;
    config.cluster_distance_threshold = 0.60f;
    config.min_cluster_weight = 0.0;
    config.min_cluster_similarity = 0.30f;
    return config;
}
}  // namespace

int main() {
    sc_config config = baseConfig();
    sc_clusterer* c = sc_create(&config);
    assert(c != nullptr);

    const float a[] = {1.f, 0.f};
    const float a2[] = {0.98f, 0.20f};
    const float b[] = {0.f, 1.f};
    int32_t id_a = -1, id_b = -1, id_short = -1, id_overlap = -1;
    assert(sc_assign(c, a, 0, 1200, 0.9f, 0, &id_a, nullptr) == SC_OK && id_a == 0);
    assert(sc_assign(c, a2, 1300, 2300, 0.9f, 0, &id_short, nullptr) == SC_OK);
    assert(id_short == id_a);
    assert(sc_assign(c, b, 2400, 3600, 0.95f, 0, &id_b, nullptr) == SC_OK && id_b != id_a);

    // Overlap assigns to the existing speaker but leaves its profile unchanged.
    float profile_before[2], profile_after[2];
    assert(sc_get_profile(c, id_b, profile_before, 2) == SC_OK);
    assert(sc_assign(c, b, 3700, 4900, 0.95f, 1, &id_overlap, nullptr) == SC_OK);
    assert(id_overlap == id_b);
    assert(sc_get_profile(c, id_b, profile_after, 2) == SC_OK);
    assert(std::fabs(profile_before[0] - profile_after[0]) < 0.0001f);
    assert(std::fabs(profile_before[1] - profile_after[1]) < 0.0001f);
    float profile[2];
    assert(sc_get_profile(c, id_a, profile, 2) == SC_OK);
    assert(profile[0] > 0.9f && profile[1] < 0.4f);

    // Short, noisy and overlapping segments never create new speakers.
    const float noise[] = {-1.f, 0.f};
    int32_t id_noise = -1;
    assert(sc_assign(c, noise, 5000, 5300, 0.1f, 0, &id_noise, nullptr) == SC_OK);
    assert(sc_speaker_count(c) == 2);

    // Global refinement is deterministic, and repeated finalization keeps IDs stable.
    assert(sc_finalize(c) == SC_OK);
    assert(sc_speaker_count(c) == 2);
    int32_t stable_a = -1;
    assert(sc_assign(c, a, 6000, 7200, 0.9f, 0, &stable_a, nullptr) == SC_OK);
    assert(stable_a == id_a);
    assert(sc_finalize(c) == SC_OK);
    assert(sc_speaker_count(c) == 2);
    sc_destroy(c);

    // Incremental adaptation can follow a gradually drifting voice. A tight agglomerative cut
    // splits the long drift and exposes the final observation's revised speaker ID.
    sc_config drift_config = baseConfig();
    drift_config.profile_learning_rate = 0.8f;
    drift_config.cluster_distance_threshold = 0.05f;
    sc_clusterer* drift = sc_create(&drift_config);
    assert(drift != nullptr);
    int32_t online_id = -1;
    int64_t last_observation = -1;
    for (int step = 0; step <= 7; ++step) {
        const float radians = static_cast<float>(step * 15) * 0.01745329252f;
        const float v[] = {std::cos(radians), std::sin(radians)};
        assert(sc_assign(drift, v, step * 2000, step * 2000 + 1500, 0.95f, 0,
                         &online_id, &last_observation) == SC_OK);
        assert(online_id == 0);
    }
    assert(sc_finalize(drift) == SC_OK);
    int32_t final_id = -1;
    assert(sc_get_observation_speaker(drift, last_observation, &final_id) == SC_OK);
    assert(final_id != online_id);
    assert(sc_speaker_count(drift) >= 2);
    sc_destroy(drift);

    // Close but distinct speakers remain separated at the configured cosine threshold.
    sc_clusterer* close = sc_create(&config);
    assert(close != nullptr);
    const float close_a[] = {1.f, 0.f};
    const float close_b[] = {0.79f, 0.613f};  // cosine is just below 0.80
    int32_t close_id_a = -1, close_id_b = -1;
    assert(sc_assign(close, close_a, 0, 1200, 0.9f, 0, &close_id_a, nullptr) == SC_OK);
    assert(sc_assign(close, close_b, 1300, 2500, 0.9f, 0, &close_id_b, nullptr) == SC_OK);
    assert(close_id_a != close_id_b);
    assert(sc_finalize(close) == SC_OK);
    assert(sc_speaker_count(close) == 2);
    sc_destroy(close);

    // Cannot-link: two embeddings reported as simultaneous speech (sc_constrain) never
    // merge, even when the agglomerative cut would join them.
    sc_config constrained = baseConfig();
    constrained.cluster_distance_threshold = 0.40f;  // cos 0.917 would merge without sc_constrain
    sc_clusterer* must_split = sc_create(&constrained);
    assert(must_split != nullptr);
    const float sim_a[] = {1.f, 0.f};
    const float sim_b[] = {0.917f, 0.4f};  // ~0.917 cosine to sim_a after normalization
    int32_t split_id = -1;
    int64_t obs_a = -1, obs_b = -1;
    assert(sc_assign(must_split, sim_a, 0, 3000, 1.0f, 0, &split_id, &obs_a) == SC_OK);
    assert(sc_assign(must_split, sim_b, 1000, 4000, 1.0f, 0, &split_id, &obs_b) == SC_OK);
    // One window decoded them speaking over each other: provably different people.
    assert(sc_constrain(must_split, obs_a, obs_b) == SC_OK);
    assert(sc_finalize(must_split) == SC_OK);
    int32_t split_a = -1, split_b = -1;
    assert(sc_get_observation_speaker(must_split, obs_a, &split_a) == SC_OK);
    assert(sc_get_observation_speaker(must_split, obs_b, &split_b) == SC_OK);
    assert(split_a != split_b);
    assert(sc_speaker_count(must_split) == 2);
    sc_destroy(must_split);

    // The later small-cluster cleanup must also respect cannot-link constraints.
    sc_config constrained_small = constrained;
    constrained_small.min_cluster_weight = 5000.0f;
    sc_clusterer* small_split = sc_create(&constrained_small);
    assert(small_split != nullptr);
    assert(sc_assign(small_split, sim_a, 0, 6000, 1.0f, 0, &split_id, &obs_a) == SC_OK);
    assert(sc_assign(small_split, sim_b, 1000, 2500, 1.0f, 0, &split_id, &obs_b) == SC_OK);
    assert(sc_constrain(small_split, obs_a, obs_b) == SC_OK);
    assert(sc_finalize(small_split) == SC_OK);
    assert(sc_get_observation_speaker(small_split, obs_a, &split_a) == SC_OK);
    assert(sc_get_observation_speaker(small_split, obs_b, &split_b) == SC_OK);
    assert(split_a != split_b);
    sc_destroy(small_split);

    // Same embeddings without a time conflict merge into one cluster.
    sc_clusterer* may_merge = sc_create(&constrained);
    assert(may_merge != nullptr);
    assert(sc_assign(may_merge, sim_a, 0, 3000, 1.0f, 0, &split_id, nullptr) == SC_OK);
    assert(sc_assign(may_merge, sim_b, 4000, 7000, 1.0f, 0, &split_id, nullptr) == SC_OK);
    assert(sc_finalize(may_merge) == SC_OK);
    assert(sc_speaker_count(may_merge) == 1);
    sc_destroy(may_merge);

    // Tiny clusters merge into the nearest heavy centroid; a far cluster stays untouched.
    sc_config small = baseConfig();
    small.cluster_distance_threshold = 0.60f;
    small.min_cluster_weight = 5000.0;  // anything shorter must merge or vanish
    small.min_cluster_similarity = 0.30f;
    sc_clusterer* merge_small = sc_create(&small);
    assert(merge_small != nullptr);
    const float heavy[] = {1.f, 0.f};
    const float stray[] = {0.95f, 0.31f};  // ~0.95 cosine to heavy
    const float far[] = {0.f, 1.f};
    for (int i = 0; i < 4; ++i)
        assert(sc_assign(merge_small, heavy, i * 4000, i * 4000 + 3000, 1.0f, 0, &split_id, nullptr) == SC_OK);
    assert(sc_assign(merge_small, stray, 20000, 21500, 1.0f, 0, &split_id, nullptr) == SC_OK);
    for (int i = 0; i < 3; ++i)
        assert(sc_assign(merge_small, far, 30000 + i * 4000, 30000 + i * 4000 + 3000, 1.0f, 0, &split_id, nullptr) == SC_OK);
    assert(sc_finalize(merge_small) == SC_OK);
    assert(sc_speaker_count(merge_small) == 2);
    sc_destroy(merge_small);

    // Low-confidence observations follow the nearest final centroid.
    sc_clusterer* weak = sc_create(&config);
    assert(weak != nullptr);
    int64_t weak_obs = -1;
    assert(sc_assign(weak, a, 0, 1200, 0.9f, 0, &split_id, &weak_obs) == SC_OK);
    const float weak_overlap[] = {0.97f, 0.26f};
    assert(sc_assign(weak, weak_overlap, 1300, 4300, 0.5f, 1, &split_id, nullptr) == SC_OK);
    assert(sc_finalize(weak) == SC_OK);
    int32_t weak_id = -1;
    assert(sc_get_observation_speaker(weak, weak_obs, &weak_id) == SC_OK);
    assert(weak_id == 0);
    sc_destroy(weak);

    // Invalid arguments are rejected without state changes.
    sc_clusterer* guard = sc_create(&config);
    assert(guard != nullptr);
    int32_t guard_id = 42;
    assert(sc_assign(guard, a, -1, 100, 1.f, 0, &guard_id, nullptr) == SC_INVALID_ARGUMENT);
    assert(guard_id == 42);
    assert(sc_assign(guard, a, 0, 100, 1.5f, 0, &guard_id, nullptr) == SC_INVALID_ARGUMENT);
    float bad[] = {0.f, 0.f};
    assert(sc_assign(guard, bad, 0, 100, 1.f, 0, &guard_id, nullptr) == SC_INVALID_ARGUMENT);
    sc_destroy(guard);
    assert(sc_create(nullptr) == nullptr);
    sc_config bad_config = baseConfig();
    bad_config.cluster_distance_threshold = -1.f;
    assert(sc_create(&bad_config) == nullptr);

    // Capacity: observations beyond the limit report failure instead of corrupting state.
    sc_config cap_config = baseConfig();
    cap_config.min_duration_ms = 0;
    cap_config.min_quality = 0.f;
    sc_clusterer* cap = sc_create(&cap_config);
    assert(cap != nullptr);
    bool reached_capacity = false;
    for (int i = 0; i < 40000; ++i) {
        int32_t cap_id = -1;
        if (sc_assign(cap, a, i, i + 1, 1.f, 0, &cap_id, nullptr) == SC_CAPACITY_REACHED) {
            reached_capacity = true;
            break;
        }
    }
    assert(reached_capacity);
    sc_destroy(cap);

    return 0;
}
