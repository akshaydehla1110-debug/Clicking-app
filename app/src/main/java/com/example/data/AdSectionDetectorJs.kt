package com.example.data

/**
 * Shared DOM + visual heuristic JavaScript used by OnDeviceAdTester, AutomationWebViewBridge,
 * and LiveScrollClickSelectorPanel to discover ALL visible ad sections across a page.
 */
object AdSectionDetectorJs {

    val DETECT_ALL_ADS_JS: String = """
        (function() {
          try {
            var candidates = [];
            var pushUnique = function(el) {
              if (!el || el.nodeType !== 1) return;
              var t = (el.tagName || '').toLowerCase();
              if (t === 'html' || t === 'body' || t === 'head' || t === 'script' || t === 'style') return;
              if (candidates.indexOf(el) === -1) candidates.push(el);
            };

            var queries = [
              '[data-mock-ad="true"]',
              '[data-staging-test-ad="true"]',
              '[data-ad-slot]',
              '[data-ad-unit]',
              '[data-ad-client]',
              '[data-ad]',
              '[data-dfp]',
              '[data-google-query-id]',
              'ins.adsbygoogle',
              'iframe[id*="ad" i], iframe[src*="ad" i], iframe[title*="ad" i], iframe[name*="google_ads" i]',
              'div[id*="ad-" i], div[id*="ad_" i], div[id^="ad" i], div[id*="ads" i], section[id*="ad" i], aside[id*="ad" i]',
              '[class*="ad-slot" i], [class*="ad-banner" i], [class*="ad-box" i], [class*="ad-container" i], [class*="ad-wrapper" i], [class*="ad_" i], [class*="ads-" i], [class*="ads_" i]',
              '[class*="advertisement" i], [class*="sponsored" i], [class*="promo-banner" i], [class*="mock-ad" i]',
              'a[data-ad-dest], [aria-label*="advertisement" i], [aria-label*="sponsored" i]'
            ];

            queries.forEach(function(q) {
              try {
                document.querySelectorAll(q).forEach(pushUnique);
              } catch(e) {}
            });

            // Visual text marker sweep: find visible "Sponsored" / "Advertisement" / "Promoted" labels
            try {
              var badgeNodes = document.querySelectorAll('span, div, p, small, label');
              for (var b = 0; b < badgeNodes.length && b < 400; b++) {
                var node = badgeNodes[b];
                if (node.children.length > 2) continue;
                var txt = (node.innerText || '').trim().toLowerCase();
                if (txt === 'sponsored' || txt === 'advertisement' || txt === 'promoted' || txt === 'ad') {
                  var card = node.closest('[data-mock-ad], [data-ad-slot], article, section, aside, div');
                  if (card) {
                    var cr = card.getBoundingClientRect();
                    if (cr.width >= 60 && cr.width <= 1300 && cr.height >= 40 && cr.height <= 900) {
                      pushUnique(card);
                    }
                  }
                }
              }
            } catch(e) {}

            function isVisibleBox(el) {
              var st = window.getComputedStyle(el);
              if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0) return false;
              var r = el.getBoundingClientRect();
              return r.width >= 24 && r.height >= 18;
            }

            // Keep visible elements only
            var visibleList = candidates.filter(isVisibleBox);

            // Deduplicate nested containers: if parent contains a tighter child ad container, prefer tighter child unless parent is [data-mock-ad]/[data-ad-slot]
            var deduped = visibleList.filter(function(el) {
              var isExplicit = el.getAttribute('data-mock-ad') === 'true' ||
                el.getAttribute('data-staging-test-ad') === 'true' ||
                el.hasAttribute('data-ad-slot');
              if (isExplicit) {
                // Skip if inside another explicit ad card
                var parentMock = el.parentElement ? el.parentElement.closest('[data-mock-ad="true"], [data-staging-test-ad="true"], [data-ad-slot]') : null;
                return !parentMock;
              }
              for (var j = 0; j < visibleList.length; j++) {
                var other = visibleList[j];
                if (other !== el && el.contains(other)) {
                  return false;
                }
              }
              return true;
            });

            function uniqueCss(el) {
              if (!el || el.nodeType !== 1) return '';
              if (el.id) return '#' + el.id.replace(/([^a-zA-Z0-9_-])/g, '\\$1');
              var ds = el.getAttribute('data-slot-id');
              if (ds) return '[data-slot-id="' + ds + '"]';
              var parts = [];
              var cur = el;
              while (cur && cur.nodeType === 1 && cur.tagName.toLowerCase() !== 'html' && parts.length < 5) {
                var seg = cur.tagName.toLowerCase();
                if (cur.id) {
                  parts.unshift('#' + cur.id.replace(/([^a-zA-Z0-9_-])/g, '\\$1'));
                  break;
                }
                var sib = cur;
                var nth = 1;
                while ((sib = sib.previousElementSibling) != null) {
                  if (sib.tagName === cur.tagName) nth++;
                }
                if (nth > 1) seg += ':nth-of-type(' + nth + ')';
                parts.unshift(seg);
                cur = cur.parentElement;
              }
              return parts.join(' > ');
            }

            var out = [];
            for (var i = 0; i < deduped.length && out.length < 30; i++) {
              var el = deduped[i];
              var r = el.getBoundingClientRect();
              var link = el.tagName.toLowerCase() === 'a'
                ? el
                : (el.querySelector('a[href]') || el.closest('a[href]'));
              var btn = el.querySelector('button:not(.btn-block), [role="button"], input[type="button"], input[type="submit"], [data-ad-dest]');
              var anyBtn = btn || el.querySelector('button');
              var clickEl = link || btn || anyBtn || el;
              var img = el.tagName.toLowerCase() === 'img' ? el : el.querySelector('img');
              var dest = (link && link.getAttribute('href')) ||
                el.getAttribute('data-ad-dest') ||
                (clickEl && clickEl.getAttribute && clickEl.getAttribute('data-ad-dest')) ||
                (el.tagName.toLowerCase() === 'iframe' ? (el.getAttribute('src') || '') : '') || '';
              var title = el.getAttribute('data-ad-title') ||
                el.getAttribute('aria-label') ||
                (img && img.getAttribute('alt')) ||
                (el.innerText || '').trim().split('\n')[0] ||
                el.getAttribute('data-slot-id') ||
                el.id ||
                ('Ad Section #' + (out.length + 1));

              var clsStr = ((el.className || '') + ' ' + (el.id || '')).toLowerCase();
              var isMock = el.getAttribute('data-mock-ad') === 'true' ||
                el.getAttribute('data-staging-test-ad') === 'true' ||
                clsStr.indexOf('mock-ad') !== -1;

              out.push({
                slotId: el.getAttribute('data-slot-id') || el.getAttribute('data-ad-slot') || el.id || ('ad-slot-' + (out.length + 1)),
                title: String(title).trim().slice(0, 100),
                imageUrl: img ? (img.currentSrc || img.getAttribute('src') || '') : '',
                destinationUrl: dest,
                clickableSelector: uniqueCss(clickEl),
                containerSelector: uniqueCss(el),
                x: Math.round(r.left),
                y: Math.round(r.top),
                width: Math.round(r.width),
                height: Math.round(r.height),
                isVisible: r.width >= 24 && r.height >= 18,
                isClickable: Boolean(link || anyBtn || el.onclick || r.width >= 24),
                isMock: isMock
              });
            }
            return JSON.stringify(out);
          } catch(err) {
            return '[]';
          }
        })();
    """.trimIndent()
}
