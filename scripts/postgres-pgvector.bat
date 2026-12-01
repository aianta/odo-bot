@echo off
REM Build OdoBot's Postgres image (postgres:19 + pgvector) and run it as odobot-postgres. See postgres-pgvector.sh.
REM   scripts\postgres-pgvector.bat [--recreate]
REM Runs the .sh through Git Bash.
setlocal
where bash >nul 2>nul || (echo Git Bash ^(bash^) is needed on PATH. & exit /b 1)
bash "%~dp0postgres-pgvector.sh" %*
exit /b %ERRORLEVEL%
