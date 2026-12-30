# Call Admin Desktop (Python)

## Run local
```bash
python -m pip install -r requirements.txt
python main.py
```

## Login behavior
- Login UI only asks for admin login data: `Room Code` and `Admin Phone`.
- Supabase connection is app config (not user input on login screen).

Set Supabase config by one of these ways:
1. Environment variables:
   - `SUPABASE_URL`
   - `SUPABASE_KEY`
2. `desktop_py/settings.json`:
```json
{
  "supabase_url": "https://YOUR_PROJECT.supabase.co",
  "supabase_key": "YOUR_SUPABASE_KEY"
}
```
When running `.exe`, `settings.json` is read from the same folder as the exe.

## Build exe
```bash
build-exe.bat
```

Output:
`desktop_py/dist/CallAdminDesktop.exe`
