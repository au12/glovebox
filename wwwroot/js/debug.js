/* Loaded only while debug mode is on (Admin > Help and diagnostics). Tells the server what goes wrong in this
   browser: script errors, requests that fail or take long, slow pages. What people type never goes along. */
(function () {
    if (window.gbDebug) return;
    var queue = [], timer = null, sent = 0;
    var page = location.pathname + location.hash;
    function note(kind, text) {
        if (sent > 2000) return; /* a page stuck in an error loop */
        sent++;
        queue.push(kind + ' page=' + page + ' ' + String(text).slice(0, 1500));
        if (queue.length >= 40) flush();
        else if (!timer) timer = setTimeout(flush, 3000);
    }
    function flush(leaving) {
        clearTimeout(timer);
        timer = null;
        if (!queue.length) return;
        var body = JSON.stringify(queue.splice(0, 100));
        if (leaving === true && navigator.sendBeacon) navigator.sendBeacon('/api/debug/client', new Blob([body], { type: 'application/json' }));
        else real('/api/debug/client', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: body }).catch(function () { });
    }
    var real = window.fetch.bind(window);
    window.gbDebug = { note: note, flush: flush };
    window.addEventListener('error', function (e) {
        if (e.target && e.target !== window && e.target.src) note('load-failed', e.target.src);
        else note('error', (e.message || '') + ' at ' + (e.filename || '') + ':' + (e.lineno || 0) + ':' + (e.colno || 0) + ' ' + ((e.error && e.error.stack) || ''));
    }, true);
    window.addEventListener('unhandledrejection', function (e) { note('rejection', (e.reason && (e.reason.stack || e.reason.message)) || e.reason || ''); });
    ['error', 'warn'].forEach(function (level) {
        var before = console[level].bind(console);
        console[level] = function () {
            before.apply(null, arguments);
            try { note('console-' + level, Array.prototype.map.call(arguments, String).join(' ')); } catch (e) { }
        };
    });
    window.fetch = function (input, init) {
        var url = typeof input === 'string' ? input : (input && input.url) || '', t0 = performance.now(), method = (init && init.method) || 'GET';
        return real(input, init).then(function (r) {
            var ms = Math.round(performance.now() - t0);
            if (!r.ok || ms > 2000) note('request', method + ' ' + url + ' ' + r.status + ' ms=' + ms);
            return r;
        }, function (e) {
            note('request', method + ' ' + url + ' failed after ' + Math.round(performance.now() - t0) + ' ms: ' + e);
            throw e;
        });
    };
    if (window.jQuery) {
        jQuery(document).ajaxSend(function (e, x) { x.gbAt = performance.now(); });
        jQuery(document).ajaxComplete(function (e, x, o) {
            var ms = Math.round(performance.now() - (x.gbAt || performance.now()));
            if (x.status >= 400 || x.status === 0 || ms > 2000) note('request', (o.type || 'GET') + ' ' + o.url + ' ' + x.status + ' ms=' + ms + ' ' + (x.statusText || ''));
        });
    }
    window.addEventListener('load', function () {
        setTimeout(function () {
            var n = performance.getEntriesByType && performance.getEntriesByType('navigation')[0];
            note('page', (n ? 'server=' + Math.round(n.responseStart) + 'ms ready=' + Math.round(n.domContentLoadedEventEnd) + 'ms loaded=' + Math.round(n.loadEventEnd) + 'ms ' : '')
                + 'screen=' + innerWidth + 'x' + innerHeight + '@' + devicePixelRatio + ' ' + navigator.userAgent);
        }, 0);
    });
    try {
        new PerformanceObserver(function (list) {
            list.getEntries().forEach(function (e) { if (e.duration > 300) note('stuck', 'the page did nothing for ' + Math.round(e.duration) + ' ms'); });
        }).observe({ entryTypes: ['longtask'] });
    } catch (e) { }
    document.addEventListener('visibilitychange', function () { if (document.visibilityState === 'hidden') flush(true); });
    window.addEventListener('pagehide', function () { flush(true); });
})();
