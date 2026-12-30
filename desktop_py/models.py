from __future__ import annotations

from dataclasses import dataclass, field


@dataclass
class UserDto:
    phone: str = ""
    role: str = ""
    ip: str = ""
    last_active: int = 0
    hangup_delay_sec: int = 0
    recall_delay_sec: int = 0
    max_hangup_delay_sec: int = 0
    max_recall_delay_sec: int = 0
    group_id: str = ""
    current_partner: str = ""
    pair_role: str = ""
    call_mode: str = "bidirectional"
    pair_timestamp: int = 0
    status: str = ""
    recall_timestamp: int = 0
    bidirectional_completed: bool = False
    status_timestamp: int = 0
    status_paring: bool = False
    disconnected: bool = False
    account_balance: int = 0
    insufficient_balance: bool = False
    always_pair_zero_balance: bool = False
    reservation: str = ""
    reservation_ts: int = 0
    room_code: str = ""
    created_at: str = ""
    updated_at: str = ""


@dataclass
class GroupDto:
    id: str = ""
    name: str = ""
    members: list[str] = field(default_factory=list)
    auto_pairing_enabled: bool = False
    next_pairing_check_ts: int = 0
    room_code: str = ""
    created_at: str = "" # ISO timestamp
    updated_at: str = "" # ISO timestamp


@dataclass
class GlobalConfigDto:
    room_code: str = ""
    default_hangup_delay_sec: int = 10
    default_recall_delay_sec: int = 7
    default_max_hangup_delay_sec: int = 0
    default_max_recall_delay_sec: int = 0
    master_auto_call_enabled: bool = False


@dataclass
class AutoPairingDto:
    id: str = "global"
    enabled: bool = False
    next_pairing_check_ts: int = 0
    controller_id: str = ""
    controller_ts: int = 0
    test_mode: bool = False
    room_code: str = ""


@dataclass
class ScheduleDto:
    id: str = ""
    room_code: str = ""
    start_time: str = "00:00"
    end_time: str = "00:00"
    scope: str = "system"
    target_group_id: str = ""
    schedule_enabled: bool = False
    enabled: bool = False
    days_of_week: str = "1,2,3,4,5,6,7"
    run_on_date: str = ""
    last_updated: int = 0


@dataclass
class StatDto:
    id: str = ""
    from_phone: str = ""
    to_phone: str = ""
    start_ts: int = 0
    end_ts: int = 0
    room_code: str = ""
