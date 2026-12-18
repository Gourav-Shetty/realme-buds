"""Retry schedule for the Windows app's bounded auto-reconnect."""

from typing import Iterator


def retry_delays() -> Iterator[float]:
    """Back off from 5 s, doubling up to a 30 s cap: 5, 10, 20, 30, 30, ...

    The consumer owns the time budget; it stops once 60 s have elapsed.
    """
    delay = 5.0
    while True:
        yield delay
        delay = min(delay * 2, 30.0)
