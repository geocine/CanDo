# Run once: sets up speech to text for CanDo's recorder on this PC. Needs an NVIDIA card with 5 GB free, and ffmpeg.
# Downloads about 3 GB into this folder, each file checked. Nothing is started; the relay loads the model when a recording needs it.
$ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
Set-Location $PSScriptRoot
if (-not (Get-Command ffmpeg -ErrorAction Ignore)) { throw 'Install ffmpeg first: winget install Gyan.FFmpeg' }
$llama = 'https://github.com/ggml-org/llama.cpp/releases/download/b13702' # MIT
$model = 'https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF/resolve/3b2c29585c2180452ccb14d3b6b58127f352400d' # Apache 2.0
$files = @(
    @("$llama/llama-b13702-bin-win-cuda-12.4-x64.zip", '36f072d90004556afa0ef7382ed87697e48bbb8c9b26f18ad5a6ff6bedb2a2d0'),
    @("$llama/cudart-llama-bin-win-cuda-12.4-x64.zip", '8c79a9b226de4b3cacfd1f83d24f962d0773be79f1e7b75c6af4ded7e32ae1d6'),
    @("$model/Qwen3-ASR-1.7B-Q8_0.gguf", 'cd5f5ce9d7c9c03ff47d54d7f2726e63a39e61e3001640c5d08b6e4d3aed1e6d'),
    @("$model/mmproj-Qwen3-ASR-1.7B-BF16.gguf", 'bcce9cc8214aa8b853e379df109f9c809d65857e2f20e26603d600a89f0e0ec2')
)
foreach ($f in $files) {
    $name = Split-Path $f[0] -Leaf
    if ($name -like '*.zip' -and (Test-Path llama\done.txt)) { continue }
    if (-not (Test-Path $name)) { "Downloading $name"; & curl.exe -sSfL -o "$name.part" $f[0]; if ($LASTEXITCODE) { throw "Could not download $name" }
        if ((Get-FileHash "$name.part" -Algorithm SHA256).Hash -ne $f[1]) { Remove-Item "$name.part"; throw "$name is not the expected file" }
        Move-Item "$name.part" $name }
    if ($name -like '*.zip') { Expand-Archive $name llama -Force }
}
if (-not (Test-Path llama\llama-server.exe)) { throw 'llama-server.exe is missing' }
'ok' | Set-Content llama\done.txt; Remove-Item *.zip # unpacked
'Ready. Restart the relay if it is running.'
