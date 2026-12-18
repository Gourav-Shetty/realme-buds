from itertools import islice

from t200x_reconnect import retry_delays


def test_backoff_doubles_from_5s_and_caps_at_30s():
    assert list(islice(retry_delays(), 5)) == [5, 10, 20, 30, 30]
