#ifndef SPEECHNOTES_DIARIZATION_SPEAKER_CLUSTER_H
#define SPEECHNOTES_DIARIZATION_SPEAKER_CLUSTER_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct sc_clusterer sc_clusterer;

typedef enum sc_status {
    SC_OK = 0,
    SC_INVALID_ARGUMENT = 1,
    SC_ALLOCATION_FAILURE = 2,
    SC_CAPACITY_REACHED = 3
} sc_status;

typedef struct sc_config {
    uint32_t embedding_dim;
    float similarity_threshold;         /* cosine similarity for live matching, in [-1, 1] */
    uint32_t min_duration_ms;           /* shorter solo spans cannot start/train a speaker */
    float min_quality;                  /* quality is expected in [0, 1] */
    float profile_learning_rate;        /* [0, 1], used for online profile updates */
    float cluster_distance_threshold;   /* average-linkage cosine-distance cut, in [0, 2] */
    float min_cluster_weight;           /* lighter clusters merge into the nearest heavier one */
    float min_cluster_similarity;       /* floor similarity for the small-cluster merge */
} sc_config;

/* IDs are nonnegative and monotonically allocated. At most 32768 observations are retained;
 * additional calls return SC_CAPACITY_REACHED without changing state. */
sc_clusterer* sc_create(const sc_config* config);
void sc_destroy(sc_clusterer* clusterer);

/* overlap != 0 marks a low-confidence observation (mixed speech): it never trains a profile
 * and never creates a speaker. observation_index may be null. */
sc_status sc_assign(sc_clusterer* clusterer, const float* embedding,
                    int64_t start_ms, int64_t end_ms, float quality,
                    int overlap, int32_t* speaker_id,
                    int64_t* observation_index);

/* Marks two observations as provably different people (e.g. one window decoded them
 * speaking over each other): agglomeration must never merge their clusters. */
sc_status sc_constrain(sc_clusterer* clusterer, int64_t observation_a, int64_t observation_b);

/* Global refinement: constrained agglomerative clustering (average linkage on cosine
 * distance) over compressed observations, cut at cluster_distance_threshold; clusters too
 * light to stand alone merge into the nearest heavier centroid. Existing IDs are retained
 * when possible; IDs are never recycled. Deterministic. */
sc_status sc_finalize(sc_clusterer* clusterer);
/* Read the current label for an observation index returned by sc_assign. Labels may change at finalize. */
sc_status sc_get_observation_speaker(const sc_clusterer* clusterer,
                                     int64_t observation_index, int32_t* speaker_id);
uint32_t sc_speaker_count(const sc_clusterer* clusterer);
sc_status sc_get_profile(const sc_clusterer* clusterer, int32_t speaker_id,
                         float* output, uint32_t output_dim);

#ifdef __cplusplus
}
#endif
#endif
