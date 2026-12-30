# 🗓️ Phân Tích & Kiểm Tra: Lịch Tự Động → Tự Động Gọi

## 1. Nguyên nhân lỗi gốc

### Bug chính: **Scope mismatch** giữa `ScheduleRuntimeService` và `trigger_ping_check`

| Nơi | Giá trị scope | Ý nghĩa |
|---|---|---|
| `ScheduleRuntimeService.on_activate(scope, gid)` | `"system"` / `"all_groups"` / `"specific_group"` | Scope do DB trả về |
| `trigger_ping_check(scope, group_id)` | Chỉ xử lý `"global"` / `"group"` | Scope nội bộ cũ |
| `_finish_ping_check()` | Thiếu case `"system"` | Chưa bật gì cả |

**Hậu quả**: Scheduler gọi `trigger_ping_check("system", "")` → không match bất kỳ case nào trong `_finish_ping_check` → **bật lịch nhưng tự động gọi không được kích hoạt**.

---

## 2. Luồng hoạt động đúng (sau khi sửa)

```
QTimer (30s)
  └─► _run_schedule_check()
        └─► ScheduleRuntimeService.check_and_apply()
              ├─► _is_active_now(schedule, now)  ← kiểm tra schedule_enabled + giờ + ngày
              └─► on_activate(scope, group_id)   ← gọi trigger_ping_check
                    │
                    ├─ scope="system"       → alias: "global"
                    ├─ scope="all_groups"   → giữ nguyên
                    └─ scope="specific_group" → alias: "group"
                          │
                          └─► ping_timer (26s)
                                └─► _finish_ping_check()
                                      ├─ scope="global"     → set_global_auto_pairing(True)
                                      ├─ scope="all_groups" → set_master_auto_call(True)
                                      │                        set_all_groups_auto_pairing(True)
                                      └─ scope="group"      → set_group_auto_pairing(group_id, True)
```

---

## 3. Phương án kiểm tra thủ công

### Test Case 1: Lịch phạm vi "Toàn bộ" (system/global)

**Điều kiện:**
- Tạo lịch: Phạm vi = `Hệ thống`, Giờ = giờ hiện tại ± 1 phút, Ngày = hôm nay, Trạng thái = ON
- Chờ `schedule_timer` chạy (tối đa 30 giây)

**Kiểm tra:**
1. StatusBar hiển thị `"Lịch trình: ACTIVATED: system (...)"` 
2. Tiếp theo: `"PingCheck..."` xuất hiện
3. Sau 26 giây: `"✅ Bật thành công cho phạm vi: [global]"`
4. Vào tab **Người dùng** → nút **Tự động gọi toàn cục** phải đổi thành `BẬT`
5. Kiểm tra DB: bảng `auto_pairing` → cột `enabled = true`

---

### Test Case 2: Lịch phạm vi "Tất cả các nhóm" (all_groups)

**Điều kiện:**
- Tạo lịch: Phạm vi = `Tất cả các nhóm`, Giờ = giờ hiện tại, Ngày = hôm nay, Trạng thái = ON

**Kiểm tra:**
1. StatusBar: `"ACTIVATED: all_groups (...)"`
2. Sau ping: `"✅ Bật thành công cho phạm vi: [all_groups]"`
3. Vào tab **Nhóm** → tất cả nhóm phải có `auto_pairing_enabled = true`
4. Kiểm tra DB: `global_config.master_auto_call_enabled = true` và `groups.auto_pairing_enabled = true`

---

### Test Case 3: Lịch phạm vi "Nhóm cụ thể" (specific_group)

**Điều kiện:**
- Tạo lịch: Phạm vi = `Nhóm cụ thể`, Chọn nhóm, Giờ = giờ hiện tại, Trạng thái = ON

**Kiểm tra:**
1. StatusBar: `"ACTIVATED: specific_group (...)"`
2. Sau ping: `"✅ Bật thành công cho phạm vi: [group]"`
3. Vào tab **Nhóm** → **chỉ** nhóm được chọn phải có toggle ON
4. Các nhóm khác: `auto_pairing_enabled` không thay đổi

---

### Test Case 4: Lịch kết thúc → Tắt tự động gọi

**Điều kiện:** Lịch có `end_time = giờ hiện tại - 1 phút`

**Kiểm tra:**
1. StatusBar: `"Đã tắt tự động gọi do hết lịch: [scope]"`
2. Toggle tương ứng phải đổi thành TẮT trong UI

---

## 4. Debug Log cần kiểm tra trong Console

```
# Khi scheduler kích hoạt lịch
[scheduler] ACTIVATED: system (08:00-09:00)
 
# Khi ping kiểm tra
DEBUG: Sending status_check signal to N users: [...]
DEBUG: Sending balance_check signal to N users: [...]

# Khi bật auto-pairing thành công
✅ Bật thành công cho phạm vi: [global] (N user sẵn sàng)
```

---

## 5. Các trường hợp không kích hoạt (bình thường)

| Tình huống | Log mong đợi |
|---|---|
| Lịch tắt (`schedule_enabled=false`) | `"No active schedules."` |
| Giờ ngoài khoảng | `"No active schedules."` |
| Không đủ user online | `"⚠️ Không đủ user sẵn sàng (chỉ có N, cần ≥2)"` |
| User không có số dư | Không đủ ready_users → không bật |
| Đang ping | `trigger_ping_check` ngay lập tức return |

---

## 6. Thay đổi code đã thực hiện (pyside_main.py)

### `trigger_ping_check()`
```python
# Normalize scope trước khi xử lý
if scope == "system":
    scope = "global"
elif scope == "specific_group":
    scope = "group"
```

### `_finish_ping_check()`  
```python
# Xử lý đầy đủ các scope
if self.ping_scope in ("global",):
    ap = self.api.get_auto_pairing(self.room_code)
    target_id = ap.id if ap else self.room_code
    self.api.set_global_auto_pairing(target_id, True)
elif self.ping_scope in ("all_groups", "master"):
    self.api.set_master_auto_call(self.room_code, True)
    self.api.set_all_groups_auto_pairing(self.room_code, True)
elif self.ping_scope == "group":
    self.api.set_group_auto_pairing(self.ping_group_id, True)
```

### `_on_schedule_deactivate()`
```python
# Sử dụng target_id đúng thay vì room_code
if scope in ("system", "global"):
    ap = self.api.get_auto_pairing(self.room_code)
    target_id = ap.id if ap else self.room_code
    self.api.set_global_auto_pairing(target_id, False)
```
