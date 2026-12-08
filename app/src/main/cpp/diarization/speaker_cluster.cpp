#include "speaker_cluster.h"

#include <algorithm>
#include <cmath>
#include <limits>
#include <new>
#include <vector>

namespace {
struct Observation {
    std::vector<float> embedding;  // unit length
    double weight;
    int64_t start_ms;
    int64_t end_ms;
    int32_t speaker;  // live label at assign time; final label after finalize
    bool learnable;   // clean solo speech, long and clean enough to train a profile
    bool overlapped;  // embedding came from mixed speech; never trains a profile
};
struct Speaker {
    std::vector<float> profile;  // unit length
    double weight;
};

bool normalize(const float* src, uint32_t n, std::vector<float>& out) {
    double norm2 = 0.0;
    for (uint32_t i = 0; i < n; ++i) {
        if (!std::isfinite(src[i])) return false;
        norm2 += static_cast<double>(src[i]) * src[i];
    }
    if (norm2 < 1e-12) return false;
    out.resize(n);
    const float inv = static_cast<float>(1.0 / std::sqrt(norm2));
    for (uint32_t i = 0; i < n; ++i) out[i] = src[i] * inv;
    return true;
}

float cosine(const std::vector<float>& a, const std::vector<float>& b) {
    double dot = 0.0;
    for (size_t i = 0; i < a.size(); ++i) dot += static_cast<double>(a[i]) * b[i];
    return static_cast<float>(std::max(-1.0, std::min(1.0, dot)));
}
}

struct sc_clusterer {
    sc_config config{};
    std::vector<Speaker> speakers;
    std::vector<Observation> observations;
    std::vector<std::pair<int64_t, int64_t>> constraints;  // provably different people
};

namespace {
constexpr size_t kMaxObservations = 32768;
// Compression pre-pass: only fold near-identical observations (the same voice seen from
// adjacent windows) so the agglomerative stage decides speaker identity, not compression.
constexpr float kMicroMergeSimilarity = 0.85f;
// Upper bound for the compressed set; beyond it observations attach to their closest
// compatible micro cluster and the agglomerative stage keeps deciding identity.
constexpr size_t kMaxMicroClusters = 512;
constexpr size_t kMaxConstraints = 8192;
}  // namespace

namespace {

// Compressed observation set feeding the agglomerative stage.
struct Micro {
    std::vector<float> unit;      // weighted unit centroid
    std::vector<float> raw_sum;   // unnormalized weighted sum
    double raw_weight = 0.0;      // sum of member weights
    size_t size = 0;              // member count (average-linkage weights)
    std::vector<size_t> members;  // observation indices
};

// Constrained agglomerative clustering with average linkage over cosine distance.
// Pairwise cosine distances are kept current via Lance-Williams updates; a merge is
// forbidden when any cannot-link pair crosses the two clusters. Deterministic.
std::vector<int32_t> agglomerate(const std::vector<Micro>& micros,
                                 const std::vector<std::vector<size_t>>& constraints,
                                 float cut_distance) {
    const size_t n = micros.size();
    std::vector<int32_t> labels(n, 0);
    if (n <= 1) return labels;

    struct Active {
        std::vector<float> unit;
        std::vector<float> raw_sum;
        size_t size;
        std::vector<uint64_t> conflict;  // bitset: active clusters that must never merge
        bool alive;
    };
    const size_t words = (n + 63) / 64;
    std::vector<Active> active(n);
    for (size_t i = 0; i < n; ++i) {
        active[i].unit = micros[i].unit;
        active[i].raw_sum = micros[i].raw_sum;
        active[i].size = micros[i].size;
        active[i].conflict.assign(words, 0ULL);
        active[i].alive = true;
    }
    for (size_t i = 0; i < n; ++i)
        for (size_t j : constraints[i])
            if (j != i && j < n) {
                active[i].conflict[j >> 6] |= (1ULL << (j & 63));
                active[j].conflict[i >> 6] |= (1ULL << (i & 63));
            }

    auto idx = [n](size_t i, size_t j) { return i < j ? i * n + j : j * n + i; };
    std::vector<double> dist(n * n, 0.0);
    for (size_t i = 0; i < n; ++i)
        for (size_t j = i + 1; j < n; ++j)
            dist[idx(i, j)] = std::max(0.0, 1.0 - static_cast<double>(cosine(active[i].unit, active[j].unit)));

    size_t alive_count = n;
    std::vector<int32_t> cluster_of(n);
    for (size_t i = 0; i < n; ++i) cluster_of[i] = static_cast<int32_t>(i);

    while (alive_count > 1) {
        size_t bi = n, bj = n;
        double best = std::numeric_limits<double>::infinity();
        for (size_t i = 0; i < n; ++i) {
            if (!active[i].alive) continue;
            for (size_t j = i + 1; j < n; ++j) {
                if (!active[j].alive) continue;
                // Direct bit test: cluster i is forbidden from merging with cluster j itself.
                // (An AND over the two conflict sets would only find common third parties,
                // not the pair's own constraint.)
                const bool constrained = (active[i].conflict[j >> 6] >> (j & 63)) & 1ULL;
                if (!constrained && dist[idx(i, j)] < best) {
                    best = dist[idx(i, j)];
                    bi = i; bj = j;
                }
            }
        }
        if (bi == n || best > static_cast<double>(cut_distance)) break;
        const double wi = static_cast<double>(active[bi].size);
        const double wj = static_cast<double>(active[bj].size);
        const double wsum = wi + wj;
        for (size_t k = 0; k < n; ++k) {
            if (!active[k].alive || k == bi || k == bj) continue;
            dist[idx(bi, k)] = dist[idx(bi, k)] * wi / wsum + dist[idx(bj, k)] * wj / wsum;
        }
        for (size_t w = 0; w < words; ++w) active[bi].conflict[w] |= active[bj].conflict[w];
        active[bi].size += active[bj].size;
        for (uint32_t d = 0; d < active[bi].raw_sum.size(); ++d)
            active[bi].raw_sum[d] += active[bj].raw_sum[d];
        normalize(active[bi].raw_sum.data(), static_cast<uint32_t>(active[bi].raw_sum.size()), active[bi].unit);
        active[bj].alive = false;
        std::replace(cluster_of.begin(), cluster_of.end(), static_cast<int32_t>(bj), static_cast<int32_t>(bi));
        alive_count--;
    }

    std::vector<int32_t> remap(n, -1);
    int32_t next = 0;
    for (size_t i = 0; i < n; ++i)
        if (active[i].alive) remap[i] = next++;
    for (size_t i = 0; i < n; ++i) labels[i] = remap[static_cast<size_t>(cluster_of[i])];
    return labels;
}
}  // namespace

extern "C" {
sc_clusterer* sc_create(const sc_config* cfg) {
    if (!cfg || cfg->embedding_dim == 0 || !std::isfinite(cfg->similarity_threshold) ||
        cfg->similarity_threshold < -1.f || cfg->similarity_threshold > 1.f ||
        !std::isfinite(cfg->min_quality) || cfg->min_quality < 0.f || cfg->min_quality > 1.f ||
        !std::isfinite(cfg->profile_learning_rate) || cfg->profile_learning_rate < 0.f ||
        cfg->profile_learning_rate > 1.f || !std::isfinite(cfg->cluster_distance_threshold) ||
        cfg->cluster_distance_threshold < 0.f || cfg->cluster_distance_threshold > 2.f ||
        !std::isfinite(cfg->min_cluster_weight) || cfg->min_cluster_weight < 0.f ||
        !std::isfinite(cfg->min_cluster_similarity) || cfg->min_cluster_similarity < -1.f ||
        cfg->min_cluster_similarity > 1.f) return nullptr;
    try {
        auto* c = new sc_clusterer;
        c->config = *cfg;
        return c;
    } catch (const std::bad_alloc&) { return nullptr; }
}
void sc_destroy(sc_clusterer* c) { delete c; }

sc_status sc_assign(sc_clusterer* c, const float* embedding, int64_t start_ms,
                    int64_t end_ms, float quality, int overlap,
                    int32_t* speaker_id, int64_t* observation_index) {
    if (!c || !embedding || !speaker_id || start_ms < 0 || end_ms <= start_ms ||
        !std::isfinite(quality) || quality < 0.f || quality > 1.f)
        return SC_INVALID_ARGUMENT;
    if (c->observations.size() >= kMaxObservations) return SC_CAPACITY_REACHED;
    try {
        std::vector<float> v;
        if (!normalize(embedding, c->config.embedding_dim, v)) return SC_INVALID_ARGUMENT;
        const int64_t duration = end_ms - start_ms;
        const bool overlapped = overlap != 0;
        const bool learnable = !overlapped && duration >= c->config.min_duration_ms &&
                               quality >= c->config.min_quality;
        int32_t best = -1;
        float best_similarity = -2.f;
        for (size_t i = 0; i < c->speakers.size(); ++i) {
            float sim = cosine(v, c->speakers[i].profile);
            if (sim > best_similarity) { best_similarity = sim; best = static_cast<int32_t>(i); }
        }
        if (best >= 0 && best_similarity < c->config.similarity_threshold) best = -1;
        if (best < 0 && learnable) {
            Speaker s{v, 0.0};
            c->speakers.push_back(std::move(s));
            best = static_cast<int32_t>(c->speakers.size() - 1);
        }
        const int64_t new_index = static_cast<int64_t>(c->observations.size());
        if (learnable && best >= 0) {
            const double weight = static_cast<double>(duration) * std::max(0.01f, quality);
            Speaker& s = c->speakers[static_cast<size_t>(best)];
            if (s.weight == 0.0) {
                s.profile = v;
            } else {
                const float alpha = c->config.profile_learning_rate;
                for (uint32_t i = 0; i < c->config.embedding_dim; ++i)
                    s.profile[i] = (1.f - alpha) * s.profile[i] + alpha * v[i];
                std::vector<float> normalized;
                if (normalize(s.profile.data(), c->config.embedding_dim, normalized))
                    s.profile.swap(normalized);
            }
            s.weight += weight;
            c->observations.push_back({std::move(v), weight, start_ms, end_ms, best, true, false});
        } else {
            c->observations.push_back({std::move(v), 0.0, start_ms, end_ms, best, false, overlapped});
        }
        *speaker_id = best;
        if (observation_index) *observation_index = new_index;
        return SC_OK;
    } catch (const std::bad_alloc&) { return SC_ALLOCATION_FAILURE; }
}



sc_status sc_constrain(sc_clusterer* c, int64_t observation_a, int64_t observation_b) {
    if (!c || observation_a < 0 || observation_b < 0 || observation_a == observation_b ||
        static_cast<size_t>(observation_a) >= c->observations.size() ||
        static_cast<size_t>(observation_b) >= c->observations.size()) return SC_INVALID_ARGUMENT;
    try {
        if (c->constraints.size() >= kMaxConstraints) return SC_CAPACITY_REACHED;
        c->constraints.emplace_back(observation_a, observation_b);
        return SC_OK;
    } catch (const std::bad_alloc&) { return SC_ALLOCATION_FAILURE; }
}

sc_status sc_finalize(sc_clusterer* c) {
    if (!c) return SC_INVALID_ARGUMENT;
    try {
        const uint32_t dim = c->config.embedding_dim;
        const size_t n_obs = c->observations.size();

        // ---- Observation-level cannot-link pairs reported by the caller (same-window
        // simultaneous speech: no cross-window permutation ambiguity).
        std::vector<std::vector<size_t>> obs_constraints(n_obs);
        for (const auto& pair : c->constraints) {
            const size_t i = static_cast<size_t>(pair.first);
            const size_t j = static_cast<size_t>(pair.second);
            obs_constraints[i].push_back(j);
            obs_constraints[j].push_back(i);
        }

        // ---- Compress near-identical learnable observations into micro clusters.
        // A candidate micro is skipped when any of its members is provably a different
        // person, so compression never violates a cannot-link constraint.
        std::vector<Micro> micros;
        std::vector<int32_t> obs_micro(n_obs, -1);
        for (size_t i = 0; i < n_obs; ++i) {
            const Observation& obs = c->observations[i];
            if (!obs.learnable) continue;
            int32_t target = -1;
            float best_similarity = -2.f;
            for (size_t m = 0; m < micros.size(); ++m) {
                if (micros[m].raw_weight <= 0.0) continue;
                bool constrained = false;
                for (size_t member : micros[m].members) {
                    if (std::find(obs_constraints[i].begin(), obs_constraints[i].end(), member) !=
                        obs_constraints[i].end()) {
                        constrained = true;
                        break;
                    }
                }
                if (constrained) continue;
                const float sim = cosine(obs.embedding, micros[m].unit);
                if (sim > best_similarity) { best_similarity = sim; target = static_cast<int32_t>(m); }
            }
            if (target < 0 || (best_similarity < kMicroMergeSimilarity && micros.size() < kMaxMicroClusters)) {
                if (micros.size() >= kMaxMicroClusters) {
                    // Every micro conflicts with this observation (or none exists): drop it.
                    // Identity decisions still belong to the agglomerative stage.
                    continue;
                } else {
                    Micro m;
                    m.raw_sum.assign(dim, 0.0f);
                    for (uint32_t d = 0; d < dim; ++d)
                        m.raw_sum[d] = static_cast<float>(obs.weight * obs.embedding[d]);
                    m.raw_weight = obs.weight;
                    m.size = 1;
                    m.members.push_back(i);
                    normalize(m.raw_sum.data(), dim, m.unit);
                    micros.push_back(std::move(m));
                    obs_micro[i] = static_cast<int32_t>(micros.size() - 1);
                    continue;
                }
            }
            Micro& m = micros[static_cast<size_t>(target)];
            for (uint32_t d = 0; d < dim; ++d)
                m.raw_sum[d] += static_cast<float>(obs.weight * obs.embedding[d]);
            m.raw_weight += obs.weight;
            m.size += 1;
            m.members.push_back(i);
            normalize(m.raw_sum.data(), dim, m.unit);
            obs_micro[i] = target;
        }

        // ---- Micro-level constraint adjacency.
        std::vector<std::vector<size_t>> constraints(micros.size());
        for (size_t i = 0; i < n_obs; ++i) {
            for (size_t j : obs_constraints[i]) {
                if (j <= i) continue;
                const int32_t ma = obs_micro[i], mb = obs_micro[j];
                if (ma >= 0 && mb >= 0 && ma != mb) {
                    constraints[static_cast<size_t>(ma)].push_back(static_cast<size_t>(mb));
                    constraints[static_cast<size_t>(mb)].push_back(static_cast<size_t>(ma));
                }
            }
        }

        // ---- Constrained average-linkage agglomeration, cut at the calibrated distance.
        std::vector<int32_t> micro_cluster = agglomerate(micros, constraints, c->config.cluster_distance_threshold);
        const size_t num_clusters = micros.empty() ? 0
            : static_cast<size_t>(*std::max_element(micro_cluster.begin(), micro_cluster.end())) + 1;

        struct ClusterInfo {
            std::vector<float> raw_sum;
            std::vector<float> unit;
            double weight = 0.0;
            size_t size = 0;
        };
        std::vector<ClusterInfo> clusters(num_clusters);
        for (size_t k = 0; k < num_clusters; ++k) clusters[k].raw_sum.assign(dim, 0.0f);
        for (size_t m = 0; m < micros.size(); ++m) {
            ClusterInfo& cl = clusters[static_cast<size_t>(micro_cluster[m])];
            for (uint32_t d = 0; d < dim; ++d)
                cl.raw_sum[d] += static_cast<float>(micros[m].raw_weight * micros[m].unit[d]);
            cl.weight += micros[m].raw_weight;
            cl.size += micros[m].size;
        }
        for (size_t k = 0; k < num_clusters; ++k)
            if (!normalize(clusters[k].raw_sum.data(), dim, clusters[k].unit))
                clusters[k].unit.assign(dim, 0.0f);

        // ---- Clusters too light to stand alone merge into the nearest heavier centroid.
        // The similarity floor keeps a genuinely distinct brief voice from being absorbed.
        while (true) {
            int32_t lightest = -1;
            double lightest_weight = std::numeric_limits<double>::infinity();
            for (size_t k = 0; k < clusters.size(); ++k) {
                if (clusters[k].weight > 0.0 && clusters[k].weight < c->config.min_cluster_weight &&
                    clusters[k].weight < lightest_weight) {
                    lightest_weight = clusters[k].weight;
                    lightest = static_cast<int32_t>(k);
                }
            }
            if (lightest < 0) break;
            int32_t best = -1;
            float best_similarity = -2.f;
            for (size_t k = 0; k < clusters.size(); ++k) {
                if (k == static_cast<size_t>(lightest) || clusters[k].weight < c->config.min_cluster_weight)
                    continue;
                bool conflicts = false;
                for (size_t m = 0; m < micros.size() && !conflicts; ++m) {
                    if (micro_cluster[m] != lightest) continue;
                    for (size_t other : constraints[m]) {
                        if (micro_cluster[other] == static_cast<int32_t>(k)) {
                            conflicts = true;
                            break;
                        }
                    }
                }
                if (conflicts) continue;
                const float sim = cosine(clusters[static_cast<size_t>(lightest)].unit, clusters[k].unit);
                if (sim > best_similarity) { best_similarity = sim; best = static_cast<int32_t>(k); }
            }
            if (best < 0 || best_similarity < c->config.min_cluster_similarity) break;
            ClusterInfo& light = clusters[static_cast<size_t>(lightest)];
            ClusterInfo& heavy = clusters[static_cast<size_t>(best)];
            for (uint32_t d = 0; d < dim; ++d) heavy.raw_sum[d] += light.raw_sum[d];
            heavy.weight += light.weight;
            heavy.size += light.size;
            normalize(heavy.raw_sum.data(), dim, heavy.unit);
            for (size_t m = 0; m < micros.size(); ++m)
                if (micro_cluster[m] == lightest) micro_cluster[m] = best;
            light.raw_sum.assign(dim, 0.0f);
            light.unit.assign(dim, 0.0f);
            light.weight = 0.0;
            light.size = 0;
        }

        // ---- Map final clusters to live speaker IDs by weighted votes.
        // Greedy over descending (vote, cluster) keeps IDs stable and the mapping bijective.
        struct Vote { double count; int32_t cluster; int32_t id; };
        std::vector<Vote> votes;
        for (size_t m = 0; m < micros.size(); ++m) {
            const int32_t k = micro_cluster[m];
            if (k < 0 || clusters[static_cast<size_t>(k)].weight <= 0.0) continue;
            for (size_t obs : micros[m].members) {
                const int32_t old_id = c->observations[obs].speaker;
                if (old_id < 0 || static_cast<size_t>(old_id) >= c->speakers.size()) continue;
                const double w = c->observations[obs].weight > 0.0 ? c->observations[obs].weight : 1.0;
                votes.push_back({w, k, old_id});
            }
        }
        std::sort(votes.begin(), votes.end(), [](const Vote& a, const Vote& b) {
            if (a.count != b.count) return a.count > b.count;
            if (a.cluster != b.cluster) return a.cluster < b.cluster;
            return a.id < b.id;
        });
        std::vector<int32_t> cluster_id(clusters.size(), -1);
        std::vector<bool> id_used(c->speakers.size(), false);
        for (const Vote& v : votes) {
            const size_t k = static_cast<size_t>(v.cluster);
            if (cluster_id[k] >= 0 || id_used[static_cast<size_t>(v.id)]) continue;
            cluster_id[k] = v.id;
            id_used[static_cast<size_t>(v.id)] = true;
        }
        for (size_t k = 0; k < clusters.size(); ++k) {
            if (cluster_id[k] >= 0 || clusters[k].weight <= 0.0) continue;
            cluster_id[k] = static_cast<int32_t>(c->speakers.size());
            c->speakers.push_back({std::vector<float>(dim, 0.f), 0.0});
            id_used.emplace_back(false);
        }

        // ---- Rebuild profiles; low-confidence observations follow the nearest centroid.
        std::vector<Speaker> rebuilt = c->speakers;
        for (Speaker& s : rebuilt) {
            s.weight = 0.0;
            std::fill(s.profile.begin(), s.profile.end(), 0.f);
        }
        for (size_t k = 0; k < clusters.size(); ++k) {
            if (cluster_id[k] < 0 || clusters[k].weight <= 0.0) continue;
            Speaker& s = rebuilt[static_cast<size_t>(cluster_id[k])];
            std::vector<float> center;
            if (normalize(clusters[k].raw_sum.data(), dim, center)) s.profile.swap(center);
            s.weight = clusters[k].weight;
        }
        for (size_t i = 0; i < n_obs; ++i) {
            const Observation& obs = c->observations[i];
            int32_t final_id = -1;
            if (obs.learnable && obs_micro[i] >= 0) {
                const int32_t k = cluster_id[static_cast<size_t>(micro_cluster[static_cast<size_t>(obs_micro[i])])];
                if (k >= 0 && clusters[static_cast<size_t>(micro_cluster[static_cast<size_t>(obs_micro[i])])].weight > 0.0)
                    final_id = k;
            } else {
                int32_t best = -1;
                float best_similarity = -2.f;
                for (size_t k = 0; k < clusters.size(); ++k) {
                    if (cluster_id[k] < 0 || clusters[k].weight <= 0.0) continue;
                    const float sim = cosine(obs.embedding, clusters[k].unit);
                    if (sim > best_similarity) { best_similarity = sim; best = static_cast<int32_t>(k); }
                }
                if (best >= 0 && best_similarity >= c->config.similarity_threshold)
                    final_id = cluster_id[static_cast<size_t>(best)];
            }
            c->observations[i].speaker = final_id;
        }
        // IDs with no current cluster remain allocated and retain their last valid profile.
        for (size_t id = 0; id < rebuilt.size() && id < c->speakers.size(); ++id)
            if (rebuilt[id].weight == 0.0) rebuilt[id] = c->speakers[id];
        c->speakers.swap(rebuilt);
        return SC_OK;
    } catch (const std::bad_alloc&) { return SC_ALLOCATION_FAILURE; }
}
sc_status sc_get_observation_speaker(const sc_clusterer* c, int64_t index, int32_t* speaker_id) {
    if (!c || !speaker_id || index < 0 || static_cast<size_t>(index) >= c->observations.size())
        return SC_INVALID_ARGUMENT;
    *speaker_id = c->observations[static_cast<size_t>(index)].speaker;
    return SC_OK;
}
uint32_t sc_speaker_count(const sc_clusterer* c) { return c ? static_cast<uint32_t>(c->speakers.size()) : 0; }
sc_status sc_get_profile(const sc_clusterer* c, int32_t id, float* out, uint32_t dim) {
    if (!c || !out || id < 0 || static_cast<size_t>(id) >= c->speakers.size() ||
        dim != c->config.embedding_dim) return SC_INVALID_ARGUMENT;
    std::copy(c->speakers[static_cast<size_t>(id)].profile.begin(),
              c->speakers[static_cast<size_t>(id)].profile.end(), out);
    return SC_OK;
}
}
