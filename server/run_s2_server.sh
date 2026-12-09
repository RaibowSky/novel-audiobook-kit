#!/usr/bin/env bash
# Run Fish Audio S2-Pro locally with SGLang-Omni on a Linux machine with an NVIDIA GPU (24 GB+ VRAM; tested on L4 / A100).
# Works the same on your own PC, a rented GPU (RunPod, Vast, Modal...) or a Colab notebook cell you run yourself.
#   bash server/run_s2_server.sh [WORKDIR]          then:  TTS_BACKEND=sglang TTS_URL=http://localhost:8000 python tools/gen.py ...
# S2-Pro weights: Fish Audio Research License — research / non-commercial use only. Read
#   https://huggingface.co/fishaudio/s2-pro/blob/main/LICENSE.md before using them.
# The reference voice (REF_WAV) must be a path inside WORKDIR, because the server only reads files from there.
# (A voice locked with gen.py --lock-voice is copied to WORKDIR/voices/ automatically; set S2_DIR if WORKDIR is not ~/s2.)
set -euo pipefail
W=${1:-$HOME/s2}; mkdir -p "$W"; cd "$W"
command -v uv >/dev/null || curl -LsSf https://astral.sh/uv/install.sh | sh
export PATH=$HOME/.local/bin:$PATH
[ -d sglang-omni ] || git clone -q --depth 1 --branch v0.2.0 https://github.com/sgl-project/sglang-omni.git   # same version as the package below
if [ ! -x venv/bin/sgl-omni ]; then
  uv venv venv -p 3.12
  P="--python venv/bin/python"
  uv pip install $P --prerelease=allow "sglang-omni==0.2.0"
  uv pip install $P --no-deps "descript-audiotools==0.7.2" "descript-audio-codec==1.0.0"
  uv pip install $P argbind flatten-dict julius ffmpy importlib-resources pyloudnorm pystoi torch-stoi randomname markdown2 rich tqdm tensorboard ninja "huggingface_hub[cli]"
fi
[ -f weights/s2-pro/codec.pth ] || venv/bin/hf download fishaudio/s2-pro --local-dir weights/s2-pro
if curl -s -m 3 localhost:8000/health | grep -q healthy; then echo "server already running"; exit 0; fi
( export PATH="$W/venv/bin:$PATH" VIRTUAL_ENV="$W/venv"; cd sglang-omni
  # mem_fraction / max_running_requests below suit a 24 GB card; raise max_running_requests on bigger GPUs
  nohup sgl-omni serve --model-path "$W/weights/s2-pro" --config examples/configs/s2pro_tts.yaml --port 8000 --allowed-local-media-path "$W" \
    --tts_engine.engine.mem_fraction_static 0.65 --tts_engine.engine.max_running_requests 16 \
    --preprocessing.gpu null --preprocessing.total_reserve_bytes null > "$W/server.log" 2>&1 & )
echo "starting (first start compiles kernels and can take 10-20 minutes; log: $W/server.log)"
for i in $(seq 1 180); do sleep 10; curl -s -m 3 localhost:8000/health | grep -q healthy && { echo "server ready on :8000"; exit 0; }; done
echo "server did not become healthy; see $W/server.log"; exit 1
