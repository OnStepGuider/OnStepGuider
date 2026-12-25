# Windows entry point. Python runs the same checks on GitHub and locally.
$ErrorActionPreference = "Stop"
$script = Join-Path $PSScriptRoot "tools/ci/verify.py"
if (Get-Command python -ErrorAction SilentlyContinue) {
    & python -B $script @args
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
    & py -3 -B $script @args
} else {
    throw "Python 3.10+ is required."
}
exit $LASTEXITCODE
