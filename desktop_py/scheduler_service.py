from __future__ import annotations
import time
from datetime import datetime
from typing import Callable, Any, List

try:
    from desktop_py.supabase_api import SupabaseAdminApi
    from desktop_py.models import ScheduleDto
except Exception:
    from supabase_api import SupabaseAdminApi
    from models import ScheduleDto


class ScheduleRuntimeService:
    """Service to check and apply auto-call schedules.
    Follows logic in 13-LOGIC-TU-DONG-GOI-DAY-DU.md
    """
    def __init__(self, api: SupabaseAdminApi, room_code: str) -> None:
        self.api = api
        self.room_code = room_code
        self._last_applied_schedule_id = ""

    def check_and_apply(self, 
                       on_activate: Callable[[str, str], None], 
                       on_deactivate: Callable[[str, str], None]) -> str:
        """Process schedules and trigger activation/deactivation callbacks.
        
        on_activate: (scope, group_id) -> None
        on_deactivate: (scope, group_id) -> None
        """
        try:
            schedules = self.api.get_schedules(self.room_code)
        except Exception as e:
            return f"Error fetching schedules: {e}"

        now = datetime.now()
        
        # 1. Update runtime 'enabled' state in DB for all schedules
        active_candidates: List[ScheduleDto] = []
        for s in schedules:
            should_be_active = self._is_active_now(s, now)
            
            # If changed, update in DB (Runtime heartbeat)
            if s.enabled != should_be_active:
                s.enabled = should_be_active
                self.api.set_schedule_runtime_state(s.id, should_be_active)
            
            if should_be_active:
                active_candidates.append(s)

        # 2. Pick priority schedule (earliest end time, then latest update)
        # MD says: sort by endTime (asc) then lastUpdated (desc)
        active_candidates.sort(key=lambda x: (self._time_to_minutes(x.end_time), -x.last_updated))
        
        priority_s: ScheduleDto | None = active_candidates[0] if active_candidates else None
        
        # 3. Detect changes
        if priority_s:
            if priority_s.id == self._last_applied_schedule_id:
                return f"Running: {priority_s.scope} ({priority_s.start_time}-{priority_s.end_time})"
            
            # Deactivate previous if any
            if self._last_applied_schedule_id:
                # We don't have the old schedule object handy, 
                # but typically we just need to stop whatever was running.
                # For simplicity, we trigger deactivation for the new one's "stop everything" behavior
                pass

            # Activate new
            self._last_applied_schedule_id = priority_s.id
            scope = priority_s.scope # system, all_groups, specific_group
            gid = priority_s.target_group_id or ""
            on_activate(scope, gid)
            return f"ACTIVATED: {scope} ({priority_s.start_time}-{priority_s.end_time})"
        else:
            # No active schedule
            if self._last_applied_schedule_id:
                self._last_applied_schedule_id = ""
                on_deactivate("global", "") # Generic stop
                return "All schedules finished. Auto-call disabled."
            return "No active schedules."

    def _is_active_now(self, s: ScheduleDto, now: datetime) -> bool:
        if not s.schedule_enabled:
            return False
            
        # 1. Time overlap
        start_m = self._time_to_minutes(s.start_time)
        end_m = self._time_to_minutes(s.end_time)
        curr_m = now.hour * 60 + now.minute
        
        # Handle overnight (e.g. 22:00 to 02:00)
        time_match = False
        if start_m <= end_m:
            time_match = (start_m <= curr_m < end_m)
        else:
            time_match = (curr_m >= start_m or curr_m < end_m)
            
        if not time_match:
            return False
            
        # 2. Date/Day overlap
        if s.run_on_date:
            # Format usually YYYY-MM-DD
            try:
                if now.strftime("%Y-%m-%d") == s.run_on_date:
                    return True
                return False
            except: pass

        if not s.days_of_week:
            return True
            
        # Day mapping: Mon=1, Tue=2, ... Sun=7
        day_num = now.isoweekday() 
        allowed_days = [int(v.strip()) for v in s.days_of_week.split(",") if v.strip().isdigit()]
        return day_num in allowed_days

    def _time_to_minutes(self, hhmm: str) -> int:
        try:
            h, m = hhmm.split(":")
            return int(h) * 60 + int(m)
        except:
            return 0
