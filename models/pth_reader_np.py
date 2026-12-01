"""pth_reader + numpy arrays, still no torch and no arbitrary pickle code (stubs only)."""
import pickle, zipfile, collections
import numpy as np
class _Storage:
    def __init__(self, dtype): self.dtype = dtype
_FLOAT, _LONG = _Storage('<f4'), _Storage('<i8')
class _DType:
    def __init__(self, code, *a): self.code = code; self.order = '<'
    def __setstate__(self, st):
        if len(st) > 1 and st[1] in ('<', '>', '|', '='): self.order = st[1]
        self.state = st
class _NDArray:
    def __setstate__(self, st):
        ver, shape, dt, fortran, raw = st
        assert isinstance(dt, _DType) and not fortran, (dt, fortran)
        assert dt.code in ('f4', 'f8', 'i4', 'i8', 'b1', 'u1'), dt.code   # plain numbers only, no objects
        o = '<' if dt.order in ('<', '=', '|') else '>'
        self.arr = np.frombuffer(raw if isinstance(raw, bytes) else raw.encode('latin1'), dtype=o + dt.code).reshape(shape).copy()
def _reconstruct(cls, shape, code):
    assert cls is _NDArray
    return _NDArray()
def _scalar(dt, raw):
    assert isinstance(dt, _DType) and dt.code in ('f4', 'f8', 'i4', 'i8', 'b1'), dt.code
    return np.frombuffer(raw, dtype='<' + dt.code)[0]
def _enc(s, enc='latin1'):
    assert isinstance(s, str) and enc == 'latin1'
    return s.encode('latin1')
def load(path):
    z = zipfile.ZipFile(path)
    pkl = [n for n in z.namelist() if n.endswith('/data.pkl')][0]
    root = pkl[:-len('data.pkl')]
    def rebuild(storage, offset, size, stride, requires_grad=False, hooks=None, metadata=None):
        n = int(np.prod(size, dtype=np.int64)) if len(size) else 1
        return storage[offset:offset + n].reshape(size).copy()
    class U(pickle.Unpickler):
        def find_class(self, mod, name):
            k = (mod, name)
            if k == ('collections', 'OrderedDict'): return collections.OrderedDict
            if k == ('torch._utils', '_rebuild_tensor_v2'): return rebuild
            if k == ('torch', 'FloatStorage'): return _FLOAT
            if k == ('torch', 'LongStorage'): return _LONG
            if k in (('numpy._core.multiarray', '_reconstruct'), ('numpy.core.multiarray', '_reconstruct')): return _reconstruct
            if k in (('numpy._core.multiarray', 'scalar'), ('numpy.core.multiarray', 'scalar')): return _scalar
            if k == ('numpy', 'ndarray'): return _NDArray
            if k == ('numpy', 'dtype'): return _DType
            if k == ('_codecs', 'encode'): return _enc
            raise pickle.UnpicklingError(f'blocked global {mod}.{name}')
        def persistent_load(self, pid):
            kind, st, key, loc, n = pid
            assert kind == 'storage'
            return np.frombuffer(z.read(root + 'data/' + key), dtype=st.dtype)
    def unwrap(o):
        if isinstance(o, _NDArray): return o.arr
        if isinstance(o, dict): return type(o)((k, unwrap(v)) for k, v in o.items())
        if isinstance(o, (list, tuple)): return type(o)(unwrap(v) for v in o)
        return o
    return unwrap(U(z.open(pkl)).load())
