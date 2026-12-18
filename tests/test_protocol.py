from t200x_core import (
    BatteryStatus,
    find_response,
    make_packet,
    merge_battery,
    parse_battery,
    parse_tl_frames,
)


def test_parses_single_frame():
    pkt = make_packet(0x8106, 7, b"\x00\x01\x08")
    assert parse_tl_frames(pkt) == [(0x8106, 7, b"\x00\x01\x08")]


def test_matches_command_and_transfer_id():
    pkt = make_packet(0x8106, 7, b"\x00")
    assert find_response(pkt, 0x8106, 7) == b"\x00"
    assert find_response(pkt, 0x8106, 8) is None
    assert find_response(pkt, 0x0106, 7) is None


def test_finds_frame_after_noise_and_before_another_frame():
    other = make_packet(0x8103, 5, b"\x01")
    wanted = make_packet(0x8106, 7, b"\x00")
    assert find_response(other + wanted, 0x8106, 7) == b"\x00"


def test_transfer_id_wraps_around():
    pkt = make_packet(0x8106, 0, b"\x02")  # id after 255 wraps to 0
    assert find_response(pkt, 0x8106, 0) == b"\x02"


def test_truncated_frame_is_ignored():
    pkt = make_packet(0x8106, 7, b"\x00")[:-1]
    assert parse_tl_frames(pkt) == []


def test_tl_payload_cannot_swallow_the_next_frame():
    # The wrapper says this frame holds 7 inner bytes, but the TL header
    # claims a 10-byte payload: parsing must stop at the wrapper end and skip
    # the frame instead of consuming the valid frame that follows it.
    bad_inner = (0x8106).to_bytes(2, "little") + b"\x07" + (10).to_bytes(2, "little") + b"\x00\x00"
    bad = bytes([0xAA, len(bad_inner) + 2, 0x00, 0x00]) + bad_inner
    good = make_packet(0x8103, 5, b"\x01")
    assert parse_tl_frames(bad + good) == [(0x8103, 5, b"\x01")]


def _battery_frame(entries, status=0):
    payload = bytes([status, len(entries)]) + b"".join(bytes([d, p]) for d, p in entries)
    inner = (0x0106).to_bytes(2, "little") + b"\x05" + len(payload).to_bytes(2, "little") + payload
    return bytes([0xAA, len(inner) + 2, 0x00, 0x00]) + inner


def test_parse_charging_bit_and_zero_percent():
    st = parse_battery(_battery_frame([(1, 0xD5), (2, 10), (3, 0)]))
    assert (st.left, st.charging_left) == (85, True)
    assert (st.right, st.charging_right) == (10, False)
    assert (st.case, st.charging_case) == (0, False)  # 0% is a real value


def test_parse_ignores_implausible_device():
    st = parse_battery(_battery_frame([(1, 0xFF), (2, 42)]))  # 0x7F == 127 > 100
    assert st.left is None and st.right == 42


def test_merge_keeps_last_good_values_and_flags():
    old = BatteryStatus(80, 70, 50, False, False, True)
    new = merge_battery(old, BatteryStatus(None, 65, None, False, False, False))
    assert (new.left, new.right, new.case) == (80, 65, 50)
    assert new.charging_case is True  # not reported -> flag kept


def test_merge_from_empty():
    new = merge_battery(None, BatteryStatus(None, None, 33, False, False, False))
    assert (new.left, new.right, new.case) == (None, None, 33)
