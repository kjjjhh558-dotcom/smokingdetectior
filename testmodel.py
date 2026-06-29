"""
모바일 앱용 흡연 동작 감지 모델 학습 및 ONNX 변환 스크립트

- 성능 개선: StandardScaler, ONNX 검증 (최신 로직)
- 데이터 로딩: 'data/smoking', 'data/non_smoking' 폴더 (기존 방식)
- 특징 추출: SensorFeaturePipeline.kt와 100% 호환
"""

import pandas as pd
import numpy as np
from sklearn.preprocessing import StandardScaler
from sklearn.ensemble import RandomForestClassifier
from sklearn.model_selection import train_test_split
from sklearn.metrics import classification_report
from sklearn.pipeline import Pipeline
import pickle
import glob
import os
import onnx
import onnxruntime as ort
from skl2onnx import convert_sklearn
from skl2onnx.common.data_types import FloatTensorType

# ==============================================================================
# 설정
# ==============================================================================
CONFIG = {
    "sampling_rate": 10.0,
    "short_window": 100,
    "long_window": 800,
    "short_step": 25,
    "long_step": 200,
    
    # ▼▼▼ 기존 코드의 경로 방식 ▼▼▼
    "smoking_path": "data/smoking/*.csv",
    "nonsmoking_path": "data/non_smoking/*.csv",
    # ▲▲▲
    
    "output_pkl_path": "smoking_model_final.pkl",
    "output_onnx_path": "smoking_model_final.onnx",
    "window_config": "multi_scale" # 88-feature
}

# ==============================================================================
# 특성 추출 함수들 (SensorFeaturePipeline.kt와 동일)
# ==============================================================================

def extract_basic_features(segment):
    if len(segment) == 0: return np.array([])
    feat = []
    for col in ['gFx', 'gFy', 'gFz', 'accX', 'accY', 'accZ', 'gyroX', 'gyroY', 'gyroZ']:
        if col in segment.columns and not segment[col].dropna().empty:
            x = segment[col].dropna().values
            feat.extend([
                np.mean(x), np.std(x), np.max(x) - np.min(x),
                np.percentile(x, 75) - np.percentile(x, 25)
            ])
        else:
            feat.extend([0, 0, 0, 0])
    try:
        if all(c in segment.columns for c in ['accX', 'accY', 'accZ']):
            acc = np.sqrt(segment.accX**2 + segment.accY**2 + segment.accZ**2).dropna()
            if not acc.empty: feat.extend([acc.mean(), acc.std()])
            else: feat.extend([0, 0])
        else: feat.extend([0, 0])
        
        if all(c in segment.columns for c in ['gyroX', 'gyroY', 'gyroZ']):
            gyro = np.sqrt(segment.gyroX**2 + segment.gyroY**2 + segment.gyroZ**2).dropna()
            if not gyro.empty: feat.extend([gyro.mean(), gyro.std()])
            else: feat.extend([0, 0])
        else: feat.extend([0, 0])
    except Exception:
        feat.extend([0, 0, 0, 0])
    return np.array(feat)

def calculate_pattern_features(puff_events, window_size, step_size, sampling_rate):
    if len(puff_events) < 2: return np.array([0] * 8)
    try:
        intervals = np.diff(puff_events) * step_size / sampling_rate
        if intervals.size == 0: return np.array([0] * 8)
        
        avg_interval = np.mean(intervals)
        interval_std = np.std(intervals)
        
        return np.array([
            avg_interval, interval_std, interval_std / (avg_interval + 1e-6),
            len(puff_events) / (window_size / sampling_rate),
            np.sum(intervals < 5.0) / len(intervals),
            np.sum(intervals > 15.0) / len(intervals),
            np.max(intervals), np.min(intervals)
        ])
    except Exception:
        return np.array([0] * 8)

def extract_features(df, window_size, step):
    if len(df) < window_size: return np.array([]), np.array([])
    features = [extract_basic_features(df.iloc[i:i+window_size]) for i in range(0, len(df) - window_size + 1, step)]
    features = [f for f in features if f.size > 0 and not np.isnan(f).any()]
    return np.array(features), np.full(len(features), 1) if features else np.array([])

def extract_multi_scale_features(df, cfg):
    if len(df) < cfg["long_window"]:
        print(f"   경고: 데이터 길이가 {len(df)}로 장기 윈도우({cfg['long_window']})보다 짧습니다.")
        print(f"   → 기본 특성 추출(40-feature)로 변경됩니다.")
        return extract_features(df, window_size=cfg["short_window"], step=cfg["short_step"])
    
    all_features = []
    for i in range(0, len(df) - cfg["long_window"] + 1, cfg["long_step"]):
        long_segment = df.iloc[i:i+cfg["long_window"]]
        short_features_in_long = []
        puff_events = []
        for j in range(0, len(long_segment) - cfg["short_window"] + 1, cfg["short_step"]):
            short_segment = long_segment.iloc[j:j+cfg["short_window"]]
            short_feat = extract_basic_features(short_segment)
            if short_feat.size > 0 and not np.isnan(short_feat).any():
                short_features_in_long.append(short_feat)
                acc_mag = np.sqrt(short_segment.accX**2 + short_segment.accY**2 + short_segment.accZ**2).dropna()
                if not acc_mag.empty and acc_mag.max() > acc_mag.mean() + 2 * acc_mag.std():
                    puff_events.append(j)
        
        if not short_features_in_long: continue
            
        pattern_features = calculate_pattern_features(
            puff_events, cfg["long_window"], cfg["short_step"], cfg["sampling_rate"]
        )
        short_features_array = np.array(short_features_in_long)
        mean_feat = np.mean(short_features_array, axis=0)
        std_feat = np.std(short_features_array, axis=0)
        final_features = np.concatenate([mean_feat, std_feat, pattern_features])
        
        if not np.isnan(final_features).any():
            all_features.append(final_features)

    if not all_features:
        return extract_features(df, window_size=cfg["short_window"], step=cfg["short_step"])
        
    return np.array(all_features), np.full(len(all_features), 1)

# ==============================================================================
# ▼▼▼ 데이터 로드 함수 (기존 코드 방식) ▼▼▼
# ==============================================================================

def read_csv_with_fallback(file_path):
    """'utf-16' (Excel) 또는 'utf-8' (워치 원본)로 CSV 읽기"""
    try:
        # 1. 'utf-16' (Excel 저장 파일) 먼저 시도
        return pd.read_csv(file_path, encoding='utf-16')
    except (UnicodeError, TypeError):
        try:
            # 2. 실패 시 'utf-8' (워치 네이티브 파일) 시도
            return pd.read_csv(file_path, encoding='utf-8')
        except Exception as e:
            print(f"   - utf-16, utf-8 모두 읽기 실패: {e}")
            return None
    except Exception as e:
        print(f"   - 파일 읽기 중 알 수 없는 오류: {e}")
        return None

def load_and_process_data(cfg):
    print("===== 1. 데이터 로딩 및 특성 추출 시작 =====")
    
    features_list = []
    labels_list = []
    
    script_dir = os.path.dirname(os.path.abspath(__file__))
    smoking_pattern = os.path.join(script_dir, cfg["smoking_path"])
    nonsmoking_pattern = os.path.join(script_dir, cfg["nonsmoking_path"])

    print(f"   스크립트 기준 경로: {script_dir}")
    print(f"   흡연 데이터 검색 패턴: {smoking_pattern}")
    print(f"   비흡연 데이터 검색 패턴: {nonsmoking_pattern}")

    datasets = {
        1: glob.glob(smoking_pattern),
        0: glob.glob(nonsmoking_pattern)
    }

    print(f"발견된 흡연 데이터 파일: {len(datasets[1])}개")
    print(f"발견된 비흡연 데이터 파일: {len(datasets[0])}개")

    for label, files in datasets.items():
        print(f"\n--- {label} 라벨 데이터 처리 중 ---")
        for file_path in files:
            filename = os.path.basename(file_path)
            print(f"  파일 처리: {filename}")
            
            df = read_csv_with_fallback(file_path)
            if df is None:
                continue

            # (iPhone 다운샘플링 로직은 '기존 코드'에 없었으므로 제외)

            if cfg["window_config"] == 'multi_scale':
                features, _ = extract_multi_scale_features(df, cfg)
            else:
                features, _ = extract_features(df, window_size=cfg["short_window"], step=cfg["short_step"])

            if features.size > 0:
                features_list.append(features)
                labels_list.append(np.full(features.shape[0], label))
                print(f"   → {features.shape[0]}개 세그먼트, {features.shape[1]}개 특성 추출 완료")

    if not features_list: return np.array([]), np.array([])
    
    min_dim = min(f.shape[1] for f in features_list)
    if len(set(f.shape[1] for f in features_list)) > 1:
        print(f"\n경고: 특성 차원이 통일되지 않았습니다. 가장 작은 차원({min_dim})으로 강제 통일합니다.")
        features_list = [f[:, :min_dim] for f in features_list]

    X = np.vstack(features_list)
    y = np.concatenate(labels_list)
    print(f"\n최종 데이터셋: 총 {X.shape[0]}개 세그먼트, {X.shape[1]}개 특성")
    return X, y

# ==============================================================================
# 모델 학습/저장 및 ONNX 변환 (최신 코드 방식)
# ==============================================================================

def train_and_save_model(X, y, output_path):
    print("\n===== 2. 모델 학습 및 저장 시작 =====")
    if X.size == 0:
        print("학습할 데이터가 없습니다.")
        return None, None

    unique, counts = np.unique(y, return_counts=True)
    print(f"클래스 분포: {dict(zip(unique, counts))}")

    X_train, X_test, y_train, y_test = train_test_split(X, y, test_size=0.2, random_state=42, stratify=y)
    
    # [성능 개선] StandardScaler가 포함된 파이프라인
    pipeline = Pipeline([
        ('scaler', StandardScaler()),
        ('classifier', RandomForestClassifier(n_estimators=100, random_state=42, class_weight='balanced'))
    ])
    
    pipeline.fit(X_train, y_train)
    
    print("\n--- 모델 평가 ---")
    y_pred = pipeline.predict(X_test)
    print(classification_report(y_test, y_pred, target_names=['비흡연(0)', '흡연(1)']))
    
    with open(output_path, "wb") as f:
        pickle.dump(pipeline, f)
    print(f"✓ 모델(Pipeline) 저장 완료: {output_path}")
    return pipeline

def convert_and_verify_onnx(pipeline, n_features, output_path):
    print("\n===== 3. ONNX 모델 변환 및 검증 시작 =====")
    if pipeline is None:
        print("학습된 모델이 없어 ONNX 변환을 건너뜁니다.")
        return

    initial_type = [("input", FloatTensorType([None, n_features]))]
    options = {id(pipeline): {'zipmap': False}}
    
    try:
        onnx_model = convert_sklearn(pipeline, initial_types=initial_type, options=options, target_opset=12)
        with open(output_path, "wb") as f:
            f.write(onnx_model.SerializeToString())
        print(f"✓ ONNX 모델 생성 완료: {output_path}")
    except Exception as e:
        print(f"✗ ONNX 변환 실패: {e}")
        return

    print("\n--- ONNX 모델 사전 검증 ---")
    try:
        sess = ort.InferenceSession(output_path)
        input_name = sess.get_inputs()[0].name
        output_names = [o.name for o in sess.get_outputs()]

        expected_features = sess.get_inputs()[0].shape[1]
        print(f"  - ONNX 모델이 기대하는 특성 개수: {expected_features}")
        assert expected_features == n_features

        dummy_input = np.random.randn(1, n_features).astype(np.float32)
        outputs = sess.run(output_names, {input_name: dummy_input})
        
        print(f"  - ONNX 모델 출력 확인 (라벨: {outputs[0].shape}, 확률: {outputs[1].shape})")
        print("✓ ONNX 모델 사전 검증 성공! 이 모델은 안드로이드에서 잘 작동할 것입니다.")
    except Exception as e:
        print(f"✗ ONNX 모델 사전 검증 실패: {e}")

# ==============================================================================
# 메인 실행부
# ==============================================================================
if __name__ == "__main__":
    X, y = load_and_process_data(CONFIG)
    
    if X.size > 0:
        pipeline = train_and_save_model(X, y, CONFIG["output_pkl_path"])
        n_features = X.shape[1]
        convert_and_verify_onnx(pipeline, n_features, CONFIG["output_onnx_path"])
    else:
        print("\n오류: 처리할 유효한 데이터가 없어 스크립트를 종료합니다.")