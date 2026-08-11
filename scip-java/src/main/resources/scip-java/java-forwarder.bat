@echo off
rem Windows port of java-forwarder.sh. cmd.exe has no `exec`, so `call` + `exit /b` is what
rem propagates the child's exit code to the caller — without it the interpreter's own status is
rem returned and a failed compile reads as success.
call java %*
exit /b %ERRORLEVEL%
