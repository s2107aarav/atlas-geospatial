import sys
import os

sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))
os.environ["ALLOW_RANDOM_WEIGHTS"] = "true"

import test_prithvi_adapter
import test_ingest
import test_worker

def run_tests():
    print("======================================================================")
    print("RUNNING COMPLETE AI WORKER UNIT & INTEGRATION TEST SUITE")
    print("======================================================================")

    # 1. Prithvi Adapter Tests
    print("\n--- 1. Prithvi Adapter Tests ---")
    test_prithvi_adapter.test_six_band_mapping_and_order()
    print("  [PASS] test_six_band_mapping_and_order")
    test_prithvi_adapter.test_reject_invalid_band_count()
    print("  [PASS] test_reject_invalid_band_count")
    test_prithvi_adapter.test_scientific_normalization_mean_zero()
    print("  [PASS] test_scientific_normalization_mean_zero")
    test_prithvi_adapter.test_static_frame_repetition_shape()
    print("  [PASS] test_static_frame_repetition_shape")
    test_prithvi_adapter.test_time_series_t3_handling()
    print("  [PASS] test_time_series_t3_handling")
    test_prithvi_adapter.test_cls_token_exclusion_and_l2_norm()
    print("  [PASS] test_cls_token_exclusion_and_l2_norm")
    test_prithvi_adapter.test_model_provenance_metadata()
    print("  [PASS] test_model_provenance_metadata")
    test_prithvi_adapter.test_fail_loud_when_missing_weights()
    print("  [PASS] test_fail_loud_when_missing_weights")

    # 2. Ingest Tests
    print("\n--- 2. EuroSAT Ingest Tests ---")
    test_ingest.test_deterministic_uuid_and_coordinates()
    print("  [PASS] test_deterministic_uuid_and_coordinates")
    test_ingest.test_ingest_process_batch()
    print("  [PASS] test_ingest_process_batch")
    test_ingest.test_checkpoint_atomicity()
    print("  [PASS] test_checkpoint_atomicity")
    test_ingest.test_collate_corrupted_samples()
    print("  [PASS] test_collate_corrupted_samples")

    # 3. Worker Tests
    print("\n--- 3. AI Worker Preprocessing Tests ---")
    test_worker.test_spectral_indices_calculation()
    print("  [PASS] test_spectral_indices_calculation")
    test_worker.test_extract_safe_time_series_zip_valid()
    print("  [PASS] test_extract_safe_time_series_zip_valid")
    test_worker.test_extract_zip_path_traversal_rejection()
    print("  [PASS] test_extract_zip_path_traversal_rejection")
    test_worker.test_extract_zip_empty_rejection()
    print("  [PASS] test_extract_zip_empty_rejection")

    print("\n======================================================================")
    print(">>> ALL 16 PYTHON TESTS PASSED WITH 100% SUCCESS! <<<")
    print("======================================================================")

if __name__ == "__main__":
    run_tests()
