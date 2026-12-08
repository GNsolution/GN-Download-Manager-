(function() {
  var rules = window.__gnDetectorRules || {};
  var seen = window.__gnSeen || (window.__gnSeen = Object.create(null));
  var detectedItems = window.__gnDetectedList || (window.__gnDetectedList = []);
  var resIdx = window.__gnResIdx || 0;
  var hasBlobMse = !!window.__gnHasBlobMse;

  window.__gnResetSniffer = function() {
    window.__gnSeen = Object.create(null);
    seen = window.__gnSeen;
    window.__gnDetectedList = [];
    detectedItems = window.__gnDetectedList;
    window.__gnResIdx = 0;
    resIdx = 0;
    window.__gnHasBlobMse = false;
    hasBlobMse = false;
    updateHud();
  };

  function el(tag, id, cls, text) {
    var node = document.createElement(tag);
    if (id) node.id = id;
    if (cls) node.className = cls;
    if (text != null) node.textContent = text;
    return node;
  }

  function ensureHudMounted() {
    try {
      if (window.__gnShowOverlay === false) return;
      if (!document || !document.documentElement) return;
      if (!document.getElementById('gn-detector-style') && window.__gnOverlayCss) {
        var style = document.createElement('style');
        style.id = 'gn-detector-style';
        style.textContent = window.__gnOverlayCss;
        (document.head || document.documentElement).appendChild(style);
      }
      if (!document.getElementById('gn-detector-root') && document.body) {
        var root = el('div', 'gn-detector-root', '', null);

        var pill = el('div', 'gn-detector-pill', '', null);
        pill.setAttribute('role', 'button');
        pill.setAttribute('aria-label', 'GN Media Detector');
        var dot = el('span', 'gn-detector-dot', '', null);
        var label = el('span', 'gn-detector-label', '', 'Sniffing');
        var count = el('span', 'gn-detector-count', '', '0');
        pill.appendChild(dot);
        pill.appendChild(label);
        pill.appendChild(count);

        var drawer = el('div', 'gn-detector-drawer', '', null);
        var head = el('div', null, 'gn-drawer-head', null);
        var title = el('span', null, 'gn-drawer-title', 'Live Stream Sniffer');
        var closeBtn = el('button', 'gn-drawer-close', 'gn-icon-btn', '\u00d7');
        closeBtn.type = 'button';
        closeBtn.setAttribute('aria-label', 'Collapse');
        head.appendChild(title);
        head.appendChild(closeBtn);

        var list = el('div', 'gn-stream-list', '', null);
        var captureBtn = el('button', 'gn-capture-open', 'gn-capture-btn', 'Open Download Picker');
        captureBtn.type = 'button';

        drawer.appendChild(head);
        drawer.appendChild(list);
        drawer.appendChild(captureBtn);

        root.appendChild(pill);
        root.appendChild(drawer);
        document.body.appendChild(root);

        pill.addEventListener('click', function(e) {
          e.stopPropagation();
          if (detectedItems.length > 0 && drawer.classList.contains('gn-open')) {
            if (window.GnMediaBridge && window.GnMediaBridge.requestOpenPicker) {
              window.GnMediaBridge.requestOpenPicker();
            }
          } else {
            drawer.classList.toggle('gn-open');
          }
        });

        closeBtn.addEventListener('click', function(e) {
          e.stopPropagation();
          drawer.classList.remove('gn-open');
        });

        captureBtn.addEventListener('click', function(e) {
          e.stopPropagation();
          drawer.classList.remove('gn-open');
          if (window.GnMediaBridge && window.GnMediaBridge.requestOpenPicker) {
            window.GnMediaBridge.requestOpenPicker();
          }
        });
      }
    } catch (e) {}
  }

  function updateHud() {
    try {
      if (window.__gnShowOverlay === false) return;
      ensureHudMounted();
      var dot = document.getElementById('gn-detector-dot');
      var label = document.getElementById('gn-detector-label');
      var count = document.getElementById('gn-detector-count');
      var list = document.getElementById('gn-stream-list');
      if (count) count.textContent = String(detectedItems.length);
      if (dot) {
        dot.className = detectedItems.length > 0 ? 'gn-ready' : (hasBlobMse ? 'gn-mse' : '');
      }
      if (label) {
        label.textContent = detectedItems.length > 0 ? 'Captured' : (hasBlobMse ? 'MSE' : 'Sniffing');
      }
      if (list) {
        while (list.firstChild) {
          list.removeChild(list.firstChild);
        }
        var slice = detectedItems.slice(0, 6);
        if (slice.length === 0) {
          var empty = el('div', null, 'gn-stream-item', null);
          var hint = el('span', null, 'gn-stream-mime', 'Play video briefly or tap Open Download Picker');
          empty.appendChild(hint);
          list.appendChild(empty);
        } else {
          for (var i = 0; i < slice.length; i++) {
            var item = slice[i];
            var row = el('div', null, 'gn-stream-item', null);
            var b = el('span', null, 'gn-stream-badge', item.quality || 'MEDIA');
            var m = el('span', null, 'gn-stream-mime', item.mime || item.url);
            row.appendChild(b);
            row.appendChild(m);
            list.appendChild(row);
          }
        }
      }
    } catch (e) {}
  }

  function resolveUrl(u) {
    try { return new URL(u, window.location.href).href; }
    catch (e) { return u; }
  }

  function compileHostRegexes() {
    var host = (window.location && window.location.hostname || '').toLowerCase();
    var out = [];
    var platforms = Array.isArray(rules.platforms) ? rules.platforms : [];
    for (var i = 0; i < platforms.length; i++) {
      var p = platforms[i];
      var hosts = Array.isArray(p.hosts) ? p.hosts : [];
      var matchesHost = hosts.some(function(h) { return host.indexOf(h.toLowerCase()) >= 0; });
      if (matchesHost && Array.isArray(p.streamPatterns)) {
        for (var j = 0; j < p.streamPatterns.length; j++) {
          try { out.push(new RegExp(p.streamPatterns[j], 'i')); } catch (e) {}
        }
      }
    }
    return out;
  }

  var hostRegexes = compileHostRegexes();

  function isBlockedControlUrl(u) {
    if (!u || typeof u !== 'string') return false;
    var l = u.toLowerCase();
    if (l.indexOf('vnd.yt-ump') >= 0 || l.indexOf('vnd%2fyt-ump') >= 0 || l.indexOf('vnd%252fyt-ump') >= 0) return true;
    if (l.indexOf('/sabr') >= 0 || l.indexOf('?sabr=1') >= 0 || l.indexOf('&sabr=1') >= 0 || l.indexOf('sabr_enable=') >= 0) return true;
    if (l.indexOf('mime=application/') >= 0 || l.indexOf('mime%3dapplication%2f') >= 0) {
      if (l.indexOf('mpegurl') < 0 && l.indexOf('dash') < 0) return true;
    }
    var isGv = l.indexOf('googlevideo.com') >= 0 || l.indexOf('/videoplayback') >= 0;
    if (isGv && !/[?&]itag=\d+/i.test(l) && !/mime(?:_type)?=(?:video|audio|video%2f|audio%2f)/i.test(l)) {
      return true;
    }
    return false;
  }

  function canonicalKey(url) {
    var qIdx = url.indexOf('?');
    if (qIdx === -1) return url;
    var base = url.substring(0, qIdx);
    var parts = url.substring(qIdx + 1).split('&');
    var kept = [];
    for (var i = 0; i < parts.length; i++) {
      var k = parts[i].split('=')[0].toLowerCase();
      if (k === 'range' || k === 'rn' || k === 'rbuf' || k === 'bytestart' || k === 'byteend' || k === 'srfvp' || k === 'alr' || k === 'ump') {
        continue;
      }
      kept.push(parts[i]);
    }
    return kept.length ? (base + '?' + kept.join('&')) : base;
  }

  function syncPageState() {
    try {
      if (!window.GnMediaBridge || !window.GnMediaBridge.reportPageState) return;
      var href = (window.location && window.location.href) ? window.location.href : '';
      var canEl = document.querySelector('link[rel="canonical"]');
      var ogUrlEl = document.querySelector('meta[property="og:url"]');
      var canonical = (canEl && canEl.href) || (ogUrlEl && ogUrlEl.content) || '';
      var titleEl = document.querySelector('ytm-slim-video-information-renderer h2, ytd-watch-metadata h1 yt-formatted-string, meta[property="og:title"]');
      var bestTitle = titleEl ? (titleEl.content || titleEl.textContent || '') : '';
      if (!bestTitle) bestTitle = document.title || '';
      window.GnMediaBridge.reportPageState(href, bestTitle, canonical);
    } catch (e) {}
  }

  function isMediaLikeUrl(u) {
    if (!u || typeof u !== 'string') return false;
    if (isBlockedControlUrl(u)) return false;
    var l = u.toLowerCase();
    if (/\.(mp4|m4v|webm|m3u8|mpd|m4a|mp3|aac|ogg|opus)(\?|$)/i.test(l)) return true;
    if (/mime(?:_type)?=(?:video|audio|video%2f|audio%2f)/i.test(l)) return true;
    if ((l.indexOf('googlevideo.com') >= 0 || l.indexOf('/videoplayback') >= 0) && /[?&]itag=\d+/i.test(l)) return true;
    for (var i = 0; i < hostRegexes.length; i++) {
      if (hostRegexes[i].test(u)) return true;
    }
    return false;
  }

  function report(url, mime, quality) {
    if (!url || !window.GnMediaBridge) return;
    if (typeof url !== 'string') return;
    var trimmed = url.trim();
    if (!trimmed) return;
    if (trimmed.indexOf('blob:') === 0) {
      hasBlobMse = true;
      window.__gnHasBlobMse = true;
      if (!seen.__blobReported) {
        seen.__blobReported = true;
        try { window.GnMediaBridge.reportBlobPlayer(); } catch (e) {}
      }
      updateHud();
      return;
    }
    var full = resolveUrl(trimmed);
    if (!full || isBlockedControlUrl(full)) return;
    if (mime && (/vnd\.yt-ump|x-protobuf|text\/html|application\/json/i.test(mime))) return;
    var key = canonicalKey(full);
    if (seen[key]) return;
    if (Object.keys(seen).length > 350) return;
    seen[key] = true;
    detectedItems.unshift({ url: full, mime: mime || '', quality: quality || '' });
    if (detectedItems.length > 30) detectedItems.length = 30;
    try { window.GnMediaBridge.reportMedia(full, mime || '', quality || ''); } catch (e) {}
    updateHud();
  }

  function scanYouTubePlayerObject(obj, depth) {
    try {
      if (!obj || typeof obj !== 'object' || (depth || 0) > 3) return;
      var d = (depth || 0) + 1;
      var sd = obj.streamingData
        || (obj.playerResponse && obj.playerResponse.streamingData)
        || (obj.playerConfig && obj.playerConfig.streamingData)
        || (obj.response && obj.response.streamingData)
        || (obj.args && obj.args.raw_player_response && obj.args.raw_player_response.streamingData);
      if (!sd && obj.args && typeof obj.args.player_response === 'string') {
        try { scanYouTubePlayerObject(JSON.parse(obj.args.player_response), d); } catch (e) {}
      }
      if (!sd && obj.playerResponse && typeof obj.playerResponse === 'string') {
        try { scanYouTubePlayerObject(JSON.parse(obj.playerResponse), d); } catch (e) {}
      }
      if (!sd) return;
      if (sd.hlsManifestUrl && typeof sd.hlsManifestUrl === 'string') {
        report(sd.hlsManifestUrl, 'application/vnd.apple.mpegurl', 'HLS Stream');
      }
      if (sd.dashManifestUrl && typeof sd.dashManifestUrl === 'string') {
        report(sd.dashManifestUrl, 'application/dash+xml', 'DASH Stream');
      }
      var lists = [sd.formats, sd.adaptiveFormats];
      for (var l = 0; l < lists.length; l++) {
        var arr = lists[l];
        if (!Array.isArray(arr)) continue;
        for (var i = 0; i < arr.length; i++) {
          var f = arr[i];
          if (!f || f.signatureCipher || f.cipher || f.drmFamilies) continue;
          if (f.url && typeof f.url === 'string') {
            var baseMime = (f.mimeType || '').split(';')[0].trim();
            var q = f.qualityLabel || (f.height ? (f.height + 'p') : '');
            report(f.url, baseMime, q);
          }
        }
      }
    } catch (e) {}
  }

  function scanTextForMedia(txt) {
    if (!txt || typeof txt !== 'string' || txt.length > 1500000) return;
    if (txt.indexOf('streamingData') >= 0 || txt.indexOf('hlsManifestUrl') >= 0) {
      try { scanYouTubePlayerObject(JSON.parse(txt), 0); } catch (e) {}
    }
    var normalized = txt
      .replace(/\\\//g, '/')
      .replace(/\\u0026/gi, '&')
      .replace(/\\u002F/gi, '/')
      .replace(/\\u003D/gi, '=')
      .replace(/&amp;/g, '&');
    var re = /https?:\/\/[^"'\s<>\\]+(?:\.(?:mp4|m4v|webm|m3u8|mpd|m4a|mp3|ogg)(?:\?[^"'\s<>\\]*)?|\?[^"'\s<>\\]*(?:mime(?:_type)?=(?:video|audio)|videoplayback[^"'\s<>\\]*itag=\d+)[^"'\s<>\\]*)/gi;
    var m;
    var count = 0;
    while ((m = re.exec(normalized)) !== null && count < 28) {
      report(m[0], '', '');
      count++;
    }
    var jsonKeyRe = /"(?:hlsUrl|dashUrl|manifestUrl|streamUrl|videoUrl|video_url|playable_url|playable_url_quality_hd|playbackUrl|downloadAddr|playAddr|contentUrl)"\s*:\s*"(https?:\/\/[^"\\]+)"/gi;
    while ((m = jsonKeyRe.exec(normalized)) !== null && count < 36) {
      var candidate = m[1];
      if (!/\.(?:jpg|jpeg|png|webp|gif|svg|css|js)(?:\?|$)/i.test(candidate)) {
        report(candidate, '', '');
        count++;
      }
    }
  }

  function scanRoot(root, depth, shadowBudget) {
    if (!root || !root.querySelectorAll) return;
    var curDepth = depth || 0;
    var budget = shadowBudget || { count: 0 };
    try {
      var mediaEls = root.querySelectorAll('video, audio');
      var attrs = (rules.generic && Array.isArray(rules.generic.videoAttributes))
        ? rules.generic.videoAttributes
        : ['src', 'currentSrc', 'data-src', 'data-video-src', 'data-url', 'data-hd-src', 'data-sd-src'];
      for (var i = 0; i < mediaEls.length && i < 20; i++) {
        var elNode = mediaEls[i];
        var q = (elNode.videoWidth && elNode.videoHeight) ? (elNode.videoWidth + 'x' + elNode.videoHeight) : '';
        if (elNode.currentSrc) report(elNode.currentSrc, elNode.type || '', q);
        if (elNode.src) report(elNode.src, elNode.type || '', q);
        for (var a = 0; a < attrs.length; a++) {
          var attrName = attrs[a];
          if (attrName === 'src' || attrName === 'currentSrc') continue;
          var v = elNode.getAttribute(attrName);
          if (v) report(v, elNode.type || '', q);
        }
      }
      var sourceEls = root.querySelectorAll('source');
      for (var s = 0; s < sourceEls.length && s < 25; s++) {
        var srcEl = sourceEls[s];
        if (srcEl.src) report(srcEl.src, srcEl.type || '', '');
        var ds = srcEl.getAttribute('data-src');
        if (ds) report(ds, srcEl.type || '', '');
      }
      if (curDepth < 3 && budget.count < 40) {
        var hosts = root.querySelectorAll('*');
        var hostLimit = Math.min(hosts.length, 320);
        for (var h = 0; h < hostLimit && budget.count < 40; h++) {
          var hostEl = hosts[h];
          if (hostEl && hostEl.shadowRoot) {
            budget.count++;
            scanRoot(hostEl.shadowRoot, curDepth + 1, budget);
          }
        }
      }
    } catch (e) {}
  }

  function dismissSignInModals(doc) {
    try {
      var selectors = [
        'ytd-consent-bump-v2-lightbox',
        'ytm-consent-bump-v2-renderer',
        'ytm-mealbar-promo-renderer',
        'tp-yt-iron-overlay-backdrop',
        '#consent-bump',
        '.upsell-dialog-lightbox'
      ];
      var blockers = doc.querySelectorAll(selectors.join(','));
      for (var i = 0; i < blockers.length && i < 10; i++) {
        var elNode = blockers[i];
        if (elNode.getAttribute('data-gn-hidden') !== '1') {
          elNode.setAttribute('data-gn-hidden', '1');
          elNode.style.setProperty('display', 'none', 'important');
          elNode.style.setProperty('pointer-events', 'none', 'important');
        }
      }
      var dialogs = doc.querySelectorAll('[role="dialog"], [aria-modal="true"]');
      for (var d = 0; d < dialogs.length && d < 8; d++) {
        var dlg = dialogs[d];
        if (dlg.getAttribute('data-gn-checked') === '1') continue;
        dlg.setAttribute('data-gn-checked', '1');
        var txt = (dlg.textContent || '').toLowerCase();
        if ((txt.indexOf('sign in') >= 0 || txt.indexOf('log in') >= 0 || txt.indexOf('before you continue') >= 0) && txt.length < 600) {
          dlg.style.setProperty('display', 'none', 'important');
          dlg.style.setProperty('pointer-events', 'none', 'important');
        }
      }
    } catch (e) {}
  }

  function scanDoc(doc) {
    if (!doc) return;
    try {
      dismissSignInModals(doc);
      scanRoot(doc, 0, { count: 0 });
      if (window.ytInitialPlayerResponse) scanYouTubePlayerObject(window.ytInitialPlayerResponse, 0);
      if (window.ytplayer && window.ytplayer.config) scanYouTubePlayerObject(window.ytplayer.config, 0);
      try {
        var mp = doc.getElementById('movie_player');
        if (mp && typeof mp.getPlayerResponse === 'function') scanYouTubePlayerObject(mp.getPlayerResponse(), 0);
        var ytm = doc.querySelector('ytm-player');
        if (ytm && ytm.playerResponse) scanYouTubePlayerObject(ytm.playerResponse, 0);
      } catch (e) {}

      var metas = doc.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"], meta[property="og:audio"], meta[name="twitter:player:stream"]');
      for (var i = 0; i < metas.length && i < 10; i++) {
        var c = metas[i].getAttribute('content');
        if (isMediaLikeUrl(c)) report(c, '', '');
      }

      var ldScripts = doc.querySelectorAll('script[type="application/ld+json"], script#__UNIVERSAL_DATA_FOR_REHYDRATION__, script#SIGI_STATE, script#__NEXT_DATA__');
      for (var j = 0; j < ldScripts.length && j < 8; j++) {
        var scriptText = ldScripts[j].textContent || '';
        if (scriptText.length > 0 && scriptText.length < 1500000) scanTextForMedia(scriptText);
        try {
          var parsed = JSON.parse(scriptText || '{}');
          var arr = Array.isArray(parsed) ? parsed : [parsed];
          arr.forEach(function(obj) {
            if (obj && obj.contentUrl) report(obj.contentUrl, obj.encodingFormat || '', '');
          });
        } catch (e) {}
      }

      var anchors = doc.querySelectorAll('a[href]');
      for (var k = 0; k < anchors.length && k < 80; k++) {
        var h = anchors[k].href || '';
        if (/\.(mp4|m4v|webm|m3u8|mpd|m4a|mp3|ogg)(\?|$)/i.test(h)) report(h, '', '');
      }
    } catch (e) {}
  }

  var scanPending = false;
  window.__gnScanDom = function() {
    scanPending = false;
    syncPageState();
    scanDoc(document);
    try {
      if (window.performance && performance.getEntriesByType) {
        var entries = performance.getEntriesByType('resource');
        var limit = Math.min(entries.length, resIdx + 200);
        for (var i = resIdx; i < limit; i++) {
          var u = entries[i] && entries[i].name ? entries[i].name : '';
          if (isMediaLikeUrl(u)) report(u, '', '');
        }
        resIdx = limit;
        window.__gnResIdx = resIdx;
      }
    } catch (e) {}
    updateHud();
  };

  function scheduleScan() {
    if (scanPending) return;
    scanPending = true;
    setTimeout(window.__gnScanDom, 600);
  }

  if (window.__gnSnifferInstalled) {
    scheduleScan();
    return;
  }
  window.__gnSnifferInstalled = true;

  try {
    if (window.MediaSource && MediaSource.prototype && MediaSource.prototype.addSourceBuffer) {
      var origAddSb = MediaSource.prototype.addSourceBuffer;
      MediaSource.prototype.addSourceBuffer = function() {
        hasBlobMse = true;
        window.__gnHasBlobMse = true;
        if (!seen.__blobReported && window.GnMediaBridge) {
          seen.__blobReported = true;
          try { window.GnMediaBridge.reportBlobPlayer(); } catch (e) {}
        }
        scheduleScan();
        return origAddSb.apply(this, arguments);
      };
    }
  } catch (e) {}

  try {
    var srcDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (srcDesc && srcDesc.set) {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        configurable: true,
        enumerable: srcDesc.enumerable,
        get: function() { return srcDesc.get.call(this); },
        set: function(val) {
          if (typeof val === 'string') report(val, this.type || '', '');
          return srcDesc.set.call(this, val);
        }
      });
    }
  } catch (e) {}

  try {
    if (window.Response && Response.prototype) {
      var origJson = Response.prototype.json;
      if (origJson) {
        Response.prototype.json = function() {
          return origJson.apply(this, arguments).then(function(data) {
            try {
              if (data && typeof data === 'object') {
                scanYouTubePlayerObject(data, 0);
                if (data.hlsManifestUrl || data.dashManifestUrl || data.video_versions || data.playable_url || data.playbackUrl) {
                  scanTextForMedia(JSON.stringify(data));
                }
              }
            } catch (e) {}
            return data;
          });
        };
      }
      var origText = Response.prototype.text;
      if (origText) {
        Response.prototype.text = function() {
          return origText.apply(this, arguments).then(function(txt) {
            try {
              if (txt && txt.length < 1500000 && (txt.indexOf('streamingData') >= 0 || txt.indexOf('hlsManifestUrl') >= 0 || txt.indexOf('.m3u8') >= 0 || txt.indexOf('.mp4') >= 0)) {
                scanTextForMedia(txt);
              }
            } catch (e) {}
            return txt;
          });
        };
      }
    }
  } catch (e) {}

  try {
    var origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function(method, url) {
      if (typeof url === 'string' && isMediaLikeUrl(url)) report(url, '', '');
      this.addEventListener('load', function() {
        try {
          var ct = (this.getResponseHeader('content-type') || '').toLowerCase();
          if (ct.indexOf('json') >= 0 || ct.indexOf('mpegurl') >= 0 || ct.indexOf('dash') >= 0) {
            scanTextForMedia(this.responseText);
          }
        } catch (e) {}
      });
      return origOpen.apply(this, arguments);
    };
  } catch (e) {}

  if (window.fetch) {
    var origFetch = window.fetch;
    window.fetch = function(input) {
      var u = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
      if (u && isMediaLikeUrl(u)) report(u, '', '');
      return origFetch.apply(this, arguments).then(function(resp) {
        try {
          if (resp && resp.ok && resp.headers) {
            var ct = (resp.headers.get('content-type') || '').toLowerCase();
            var cl = Number(resp.headers.get('content-length') || 0);
            var isMeta = ct.indexOf('json') >= 0 || ct.indexOf('mpegurl') >= 0 || ct.indexOf('dash') >= 0;
            if (isMeta && (!cl || cl < 2097152)) {
              resp.clone().text().then(scanTextForMedia).catch(function() {});
            }
          }
        } catch (e) {}
        return resp;
      });
    };
  }

  document.addEventListener('play', scheduleScan, true);
  document.addEventListener('loadedmetadata', scheduleScan, true);
  document.addEventListener('DOMContentLoaded', scheduleScan, true);
  window.addEventListener('yt-navigate-finish', scheduleScan, true);
  window.addEventListener('yt-page-data-updated', scheduleScan, true);

  if (window.history) {
    var origPush = history.pushState;
    history.pushState = function() {
      var r = origPush.apply(this, arguments);
      scheduleScan();
      return r;
    };
    var origReplace = history.replaceState;
    history.replaceState = function() {
      var r = origReplace.apply(this, arguments);
      scheduleScan();
      return r;
    };
  }
  window.addEventListener('popstate', scheduleScan);
  window.addEventListener('hashchange', scheduleScan);

  try {
    var observeTarget = document.documentElement || document;
    if (observeTarget) {
      var observer = new MutationObserver(scheduleScan);
      observer.observe(observeTarget, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
    }
  } catch (e) {}

  window.__gnScanDom();
})();
