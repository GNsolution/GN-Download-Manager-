(function() {
  if (window.__gnChunkBridgeInstalled) return;
  window.__gnChunkBridgeInstalled = true;

  var activeControllers = Object.create(null);

  function uint8ToBase64(bytes) {
    var bin = '';
    var step = 8192;
    for (var i = 0; i < bytes.length; i += step) {
      var sub = bytes.subarray(i, Math.min(i + step, bytes.length));
      bin += String.fromCharCode.apply(null, sub);
    }
    return btoa(bin);
  }

  function withQueryRange(url, startByte, endByte) {
    if (startByte < 0) return url;
    var cleaned = url.replace(/([?&])range=[^&]*/i, '$1').replace(/[?&]$/, '');
    var sep = cleaned.indexOf('?') >= 0 ? '&' : '?';
    if (endByte >= startByte) {
      return cleaned + sep + 'range=' + startByte + '-' + endByte;
    }
    return cleaned + sep + 'range=' + startByte + '-';
  }

  function extractClen(url) {
    try {
      var m = /[?&]clen=(\d+)/i.exec(url || '');
      if (m && m[1]) {
        var n = Number(m[1]);
        if (n > 0) return n;
      }
    } catch (e) {}
    return -1;
  }

  window.__gnAbortTransfer = function(transferId) {
    var ctrl = activeControllers[transferId];
    if (ctrl) {
      try { ctrl.abort(); } catch (e) {}
      delete activeControllers[transferId];
    }
  };

  window.__gnStreamTransfer = async function(opts) {
    var id = opts.transferId;
    var bridge = window.GnChunkBridge;
    if (!bridge) return;

    var ctrl = new AbortController();
    activeControllers[id] = ctrl;

    try {
      var baseOffset = Number(opts.offsetStart || 0);
      var endByte = Number(opts.offsetEnd != null ? opts.offsetEnd : -1);
      var useQueryRange = !!opts.useQueryRange;
      var useCredentials = !!opts.useCredentials;
      var targetUrl = opts.url;
      var fetchHeaders = {};

      if (useQueryRange && baseOffset >= 0 && endByte >= baseOffset) {
        targetUrl = withQueryRange(targetUrl, baseOffset, endByte);
      } else if (baseOffset > 0 || endByte >= 0) {
        fetchHeaders['Range'] = 'bytes=' + Math.max(0, baseOffset) + '-' + (endByte >= baseOffset ? endByte : '');
      }

      var resp = await window.fetch(targetUrl, {
        method: 'GET',
        credentials: useCredentials ? 'include' : 'omit',
        headers: fetchHeaders,
        signal: ctrl.signal
      });

      if (!resp.ok && resp.status !== 206) {
        bridge.onTransferError(id, resp.status, 'HTTP ' + resp.status + ' inside Chromium fetch');
        return;
      }

      var ct = (resp.headers.get('content-type') || '').toLowerCase();
      if (!opts.allowText && (
        ct.indexOf('vnd.yt-ump') >= 0 ||
        ct.indexOf('text/html') >= 0 ||
        ct.indexOf('application/json') >= 0 ||
        ct.indexOf('x-protobuf') >= 0 ||
        ct.indexOf('text/plain') >= 0
      )) {
        bridge.onTransferError(id, 422, 'Chromium fetch received non-media control stream (' + ct + ')');
        return;
      }

      var totalExpected = Number(opts.expectedTotalBytes || -1);
      if (totalExpected <= 0) {
        var clen = extractClen(opts.url);
        if (clen > 0) totalExpected = clen;
      }
      var contentRange = resp.headers.get('content-range');
      if (contentRange && contentRange.indexOf('/') >= 0) {
        var parsedTotal = Number(contentRange.split('/').pop());
        if (parsedTotal > 0) totalExpected = parsedTotal;
      } else {
        var cl = Number(resp.headers.get('content-length') || -1);
        if (cl > 0 && baseOffset === 0 && (endByte < 0 || resp.status === 200)) {
          totalExpected = cl;
        }
      }

      if (!resp.body || !resp.body.getReader) {
        var ab = await resp.arrayBuffer();
        var allBytes = new Uint8Array(ab);
        if (allBytes.length > 0) {
          var sliceSize = 262144;
          for (var p = 0; p < allBytes.length; p += sliceSize) {
            if (ctrl.signal.aborted) return;
            var piece = allBytes.subarray(p, Math.min(p + sliceSize, allBytes.length));
            var ok = bridge.onTransferChunk(id, baseOffset + p, uint8ToBase64(piece), totalExpected);
            if (!ok) return;
          }
        }
        bridge.onTransferComplete(id, baseOffset + allBytes.length);
        return;
      }

      var reader = resp.body.getReader();
      var writeOffset = baseOffset;
      var pending = [];
      var pendingLen = 0;
      var FLUSH_BYTES = Number(opts.flushBytes || 262144);

      function flushPending() {
        if (pendingLen <= 0) return true;
        var merged = new Uint8Array(pendingLen);
        var pos = 0;
        for (var i = 0; i < pending.length; i++) {
          merged.set(pending[i], pos);
          pos += pending[i].length;
        }
        pending = [];
        pendingLen = 0;
        var ok = bridge.onTransferChunk(id, writeOffset, uint8ToBase64(merged), totalExpected);
        writeOffset += merged.length;
        return ok;
      }

      while (true) {
        if (ctrl.signal.aborted) return;
        var res = await reader.read();
        if (res.done) {
          if (!flushPending()) return;
          bridge.onTransferComplete(id, writeOffset);
          return;
        }
        if (res.value && res.value.length > 0) {
          pending.push(res.value);
          pendingLen += res.value.length;
          if (pendingLen >= FLUSH_BYTES) {
            if (!flushPending()) {
              try { await reader.cancel(); } catch (e) {}
              return;
            }
          }
        }
      }
    } catch (err) {
      if (err && err.name === 'AbortError') return;
      var msg = (err && err.message) ? err.message : String(err || 'Chromium fetch failed');
      bridge.onTransferError(id, -1, msg);
    } finally {
      delete activeControllers[id];
    }
  };

  window.__gnFetchTextViaChromium = async function(reqId, url, useCredentials) {
    var bridge = window.GnChunkBridge;
    if (!bridge) return;
    try {
      var resp = await window.fetch(url, {
        method: 'GET',
        credentials: useCredentials ? 'include' : 'omit'
      });
      if (!resp.ok) {
        bridge.onTextResult(reqId, resp.status, '', 'HTTP ' + resp.status);
        return;
      }
      var text = await resp.text();
      bridge.onTextResult(reqId, resp.status, text || '', '');
    } catch (err) {
      bridge.onTextResult(reqId, -1, '', (err && err.message) ? err.message : String(err));
    }
  };
})();
