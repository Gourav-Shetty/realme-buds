import json

from t200x_config import DEFAULT_CONFIG, load_config, save_config


def test_load_missing_file_returns_defaults(tmp_path):
    assert load_config(str(tmp_path / "config.json")) == DEFAULT_CONFIG


def test_round_trip(tmp_path):
    path = str(tmp_path / "config.json")
    save_config(path, {**DEFAULT_CONFIG, "last_port": "COM4", "auto_connect": True})
    cfg = load_config(path)
    assert cfg["last_port"] == "COM4"
    assert cfg["auto_connect"] is True


def test_corrupt_file_returns_defaults(tmp_path):
    path = tmp_path / "config.json"
    path.write_text("{not json")
    assert load_config(str(path)) == DEFAULT_CONFIG


def test_partial_file_fills_defaults_and_keeps_unknown_keys(tmp_path):
    path = tmp_path / "config.json"
    path.write_text(json.dumps({"last_port": "COM7", "future_key": 1}))
    cfg = load_config(str(path))
    assert cfg["last_port"] == "COM7"
    assert cfg["future_key"] == 1
    assert cfg["auto_connect"] == DEFAULT_CONFIG["auto_connect"]
