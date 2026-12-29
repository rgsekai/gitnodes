(function () {
    'use strict';

    window.__gitnodesHideBanners = function (selectors) {
        if (!Array.isArray(selectors) || selectors.length === 0) {
            return;
        }

        var validSelectors = selectors
            .map(function (s) { return typeof s === 'string' ? s.trim() : ''; })
            .filter(function (s) { return s.length > 0; });

        if (validSelectors.length === 0) {
            return;
        }

        var styleId = 'gitnodes-hide-banners-style';
        var styleEl = document.getElementById(styleId);
        if (!styleEl) {
            styleEl = document.createElement('style');
            styleEl.id = styleId;
            (document.head || document.documentElement).appendChild(styleEl);
        }

        styleEl.textContent = validSelectors.join(', ') + ' { display: none !important; }';
    };
})();
