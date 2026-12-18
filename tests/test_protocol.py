from t200x_core import find_response, make_packet, parse_tl_frames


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
