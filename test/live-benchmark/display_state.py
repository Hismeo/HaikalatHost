"""Passively track the Windows console display. Never request power or change a setting."""
from contextlib import contextmanager
import ctypes
import sys
import threading
import time
import uuid


def during(events, start, end):
    """Return one confirmed state for the whole window or keep the sample unqualified."""
    state = 'unknown'
    for event in events:
        when = event['epoch_ms']
        if when > end:
            break
        if when <= start:
            state = event['state']
        elif state != event['state']:
            return 'mixed'
    return state


@contextmanager
def observe_display():
    events = []
    if sys.platform != 'win32':
        yield events
        return
    # PowerSettingRegisterNotification with DEVICE_NOTIFY_CALLBACK does not require a window.
    power = ctypes.windll.powrprof
    setting = uuid.UUID('6fe69556-704a-47a0-8f24-c28d936fda47').bytes_le  # GUID_CONSOLE_DISPLAY_STATE
    first = threading.Event()
    callback = ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p, ctypes.c_ulong, ctypes.c_void_p)

    @callback
    def receive(context, message, data):
        if message == 0x8013 and data and ctypes.string_at(data, 16) == setting:  # PBT_POWERSETTINGCHANGE
            length = ctypes.c_ulong.from_address(data + 16).value
            if length == 4:
                value = ctypes.c_ulong.from_address(data + 20).value
                state = {0: 'off', 1: 'on', 2: 'dim'}.get(value, 'unknown')
                events.append(dict(epoch_ms=time.time_ns() // 1_000_000, state=state))
                first.set()
        return 0

    class Subscription(ctypes.Structure):
        _fields_ = [('callback', callback), ('context', ctypes.c_void_p)]

    subscription = Subscription(receive, None)
    handle = ctypes.c_void_p()
    guid = ctypes.create_string_buffer(setting, 16)
    result = power.PowerSettingRegisterNotification(ctypes.byref(guid), 2, ctypes.byref(subscription),
                                                    ctypes.byref(handle))
    try:
        if result == 0:
            first.wait(1)
        yield events
    finally:
        if result == 0:
            power.PowerSettingUnregisterNotification(handle)
