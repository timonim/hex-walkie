"""Spoken language detection (English or Hebrew) with tinylid from TinyASR."""
import array
import ctypes
import subprocess
from pathlib import Path

DIR = Path(__file__).resolve().parent / "lid"


class Detector:
    def __init__(self, vad=True):
        lib = self.lib = ctypes.CDLL(str(DIR / "libtinyasr.so"))
        lib.tinylid_load.restype = ctypes.c_void_p
        lib.tinylid_load.argtypes = [ctypes.c_char_p, ctypes.c_size_t]
        lib.tinylid_set_vad.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_size_t]
        lib.tinylid_set_threads.argtypes = [ctypes.c_void_p, ctypes.c_uint32]
        lib.tinylid_detect.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_size_t, ctypes.c_char_p,
                                       ctypes.c_char_p, ctypes.c_size_t, ctypes.POINTER(ctypes.c_float)]
        model = (DIR / "tinylid.bin").read_bytes()
        self.model = lib.tinylid_load(model, len(model))
        if not self.model:
            raise RuntimeError("tinylid model didn't load")
        lib.tinylid_set_threads(self.model, 4)
        if vad:
            data = (DIR / "silero_vad.onnx").read_bytes()
            if lib.tinylid_set_vad(self.model, data, len(data)) != 0:
                raise RuntimeError("voice activity model didn't load")

    def detect(self, pcm: array.array):
        """pcm: 16 kHz mono floats. Returns (language or None if no speech, probability)."""
        buf = (ctypes.c_float * len(pcm)).from_buffer(pcm)
        lang, p = ctypes.create_string_buffer(32), ctypes.c_float()
        r = self.lib.tinylid_detect(self.model, buf, len(pcm), b"en,he", lang, 32, ctypes.byref(p))
        if r < 0:
            raise RuntimeError("detection failed")
        return (lang.value.decode(), p.value) if r == 1 else (None, 0.0)


def load(path) -> array.array:
    out = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", str(path), "-ac", "1", "-ar", "16000", "-f", "f32le", "-"],
                         stdout=subprocess.PIPE, check=True).stdout
    pcm = array.array("f")
    pcm.frombytes(out)
    return pcm
