(function () {
  'use strict';
  if (window.__YiYue && window.__YiYue.__version === '1.4') return;

  // 单一规则源：由 Kotlin SiteRules.builtinRulesJson() 注入编译，不再在 JS 端硬编码重复维护
  var RULES = [];

  var RULE_WHITELIST = [
    'contentSelector', 'titleSelector', 'bookTitleSelector', 'authorSelector',
    'nextPageSelector', 'nextChapterSelector', 'prevChapterSelector', 'choiceSelector',
    'bodyParagraphs', 'metaFilter', 'strictVisibility', 'multiPageChapter',
    'unwrapPre', 'metaContent', 'guessNextChapter'
  ];

  var RULE_BOOL_KEYS = {
    bodyParagraphs: true,
    metaFilter: true,
    strictVisibility: true,
    multiPageChapter: true,
    unwrapPre: true,
    metaContent: true,
    guessNextChapter: true
  };

  var HINTS = [
    'article', '[role="article"]', 'main', '[role="main"]',
    '#chapter-content', '.chapter-content', '.chapter-inner', '#chp_raw',
    '#storytext', '.storytext', '.story-text', '.story-body', '.b-story-body-x', '.aa_ht',
    '#novel_honbun', '.p-novel__body', '.widget-episodeBody',
    '.entry-content', '.post-content', '.read-content', '#nr1', '#booktxt', '#txtcontent',
    '.prose', '#story', '.chapter', '#content', '.content'
  ];

  var NOISE_RE = /\b(?:ad|ads|advert|advertisement|sponsor|sponsored|banner|promo|related|recommend|comments?|disqus|respond|reply|share|social|follow|subscribe|newsletter|sidebar|widget|footer|copyright|breadcrumb|pagination|pager|nav-links|post-navigation|cookie|consent|popup|modal|login-prompt|donate|patreon|author-bio|age-verification|age-gate|adult-gate|nsfw-gate|gdpr|paywall)\b/i;
  var OVERLAY_ANCESTOR_SEL = '[hidden], [aria-hidden="true"], template, noscript, script, style, dialog:not([open]), #age-verification, [id*="age-gate" i], [class*="age-gate" i], [id*="adult-gate" i], [class*="cookie-banner" i], [id*="cookie-banner" i]';
  var SCENE_BREAK_RE = /^(?:[*＊✦✧★☆◆◇•·~～=\-_—─]{2,}|(?:\s*[*＊✦✧◆◇•·~～\-]\s*){3,}|#{3,})$/;
  var AGE_GATE_RE = /(?:age\s+verification|verify\s+your\s+age|confirm\s+your\s+age|adult\s+content\s+warning|this\s+story\s+contains\s+adult|are\s+you\s+(?:over|at\s+least)\s+18|just\s+a\s+moment|attention\s+required|checking\s+your\s+browser|需要年龄验证|年龄验证)/i;
  var CHAPTER_HEADING_RE = /^(?:ch(?:ap(?:ter)?)?|part|ep(?:isode)?|vol(?:ume)?|section|prolog(?:ue)?|epilog(?:ue)?)\b[\s.:：\-0-9]|^第\s*[0-9零一二三四五六七八九十百千万]+\s*[章话話節节回卷篇]/i;
  var NEXT_TEXT_RE = /^(?:[«‹<>\s\[\]【】()（）—\-]*)(?:next(?:\s+(?:chapter|page|part|episode))?|continue(?:\s+reading)?|下一[章節节頁页话話回篇]|下[章頁页回]|后一[章頁页]|次へ|次の[話ページ章]|次[話章])(?:[»›<>\s→➡➔›»\[\]【】()（）—\-]*)$/i;
  var PREV_TEXT_RE = /^(?:[«‹←⬅<>\s\[\]【】()（）—\-]*)(?:prev(?:ious)?(?:\s+(?:chapter|page|part|episode))?|上一[章節节頁页话話回篇]|上[章頁页回]|前一[章頁页]|前へ|前の[話ページ章]|前[話章])(?:[»›<>\s\[\]【】()（）—\-]*)$/i;
  var NON_CHAPTER_PATH_RE = /\/(?:login|logout|signin|signup|register|search|tags?|categor(?:y|ies)|authors?|users?|members?|profile|account|settings|donate|patreon|ko-fi|discord|privacy|terms|contact|report|abuse|comments?|reviews?|bookmarks?|feed|rss)(?:\/|$)/i;
  var STATIC_EXT_RE = /\.(?:jpg|jpeg|png|gif|webp|svg|ico|css|js|mjs|json|xml|pdf|zip|rar|7z|epub|mobi|mp3|mp4|webm)$/i;
  var CJK_CHAR_RE = /[\u3040-\u30FF\u31F0-\u31FF\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F\uFF66-\uFF9F]/;

  var INLINE_STYLE_ID = 'yiyue-inline-style';
  var INLINE_STYLE_CSS = [
    '.yiyue-inline-trans{',
    'display:block !important;',
    'margin:6px 0 14px !important;',
    'padding:6px 12px !important;',
    'border:none !important;',
    'border-left:2.5px solid #b0563a !important;',
    'background-color:rgba(176,86,58,0.06) !important;',
    'line-height:1.8 !important;',
    'font-size:0.98em !important;',
    'opacity:1 !important;',
    'word-break:break-word !important;',
    'white-space:pre-wrap !important;',
    'box-sizing:border-box !important;',
    '}',
    '.yiyue-inline-trans.yiyue-inline-trans--backup{',
    'border-left:2.5px solid #d97706 !important;',
    'background-color:rgba(217,119,6,0.07) !important;',
    '}',
    '.yiyue-inline-trans.yiyue-inline-trans--preview{',
    'opacity:0.75 !important;',
    '}',
    '.yiyue-inline-trans.yiyue-inline-trans--inside{',
    'margin:8px 0 4px !important;',
    'width:100% !important;',
    '}'
  ].join('\n');

  var customRule = null;
  var _inlineNodes = Object.create(null);
  var _inlineBoxes = Object.create(null);
  var _inlineNextIdx = 0;
  var _inlineContainer = null;
  var _inlineRule = null;
  var _inlineUseLeafDivs = false;

  function norm(s) {
    return String(s || '')
      .replace(/\u00a0/g, ' ')
      .replace(/[\u200b-\u200d\ufeff]/g, '')
      .replace(/\r/g, '')
      .replace(/[ \t]+\n/g, '\n')
      .trim();
  }

  function effectiveTextLength(text) {
    var s = String(text || '');
    var sum = 0;
    for (var i = 0; i < s.length; i++) {
      var ch = s.charAt(i);
      if (/\s/.test(ch)) {
        sum += 0.5;
      } else if (CJK_CHAR_RE.test(ch)) {
        sum += 2.5;
      } else {
        sum += 1.0;
      }
    }
    return sum;
  }

  // 智能 <ruby> 义训判定：纯平假名/长音/中点/空白属于普通振假名或傍点，剥离；含片假名/拉丁字母/汉字属于义训双关，保留
  function isRubyGloss(base, rt) {
    var b = norm(base);
    var r = norm(rt);
    if (!b || !r || b === r) return false;
    if (/^[\u3040-\u309F\u30FC\u30FB•·、。\s\u3000]+$/.test(r)) return false;
    return /[\u30A1-\u30FA\u30FD-\u30FF\uFF66-\uFF9FA-Za-z\uFF21-\uFF3A\uFF41-\uFF5A\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]/.test(r);
  }

  function processRubies(root) {
    if (!root || !root.querySelectorAll) return;
    var doc = root.ownerDocument || document;
    var rubies = root.querySelectorAll('ruby');
    for (var i = 0; i < rubies.length; i++) {
      var ruby = rubies[i];
      var out = '';
      var baseBuf = '';
      var nodes = ruby.childNodes;
      for (var j = 0; j < nodes.length; j++) {
        var n = nodes[j];
        if (n.nodeType === 3) {
          baseBuf += n.nodeValue || '';
        } else if (n.nodeType === 1) {
          var tn = n.tagName.toUpperCase();
          if (tn === 'RP') continue;
          if (tn === 'RT') {
            var rtText = norm(n.textContent || '');
            if (baseBuf && isRubyGloss(baseBuf, rtText)) {
              out += baseBuf + '（' + rtText + '）';
            } else {
              out += baseBuf;
            }
            baseBuf = '';
          } else {
            baseBuf += n.textContent || '';
          }
        }
      }
      out += baseBuf;
      ruby.replaceWith(doc.createTextNode(out));
    }
    root.querySelectorAll('rt, rp').forEach(function (n) { n.remove(); });
  }

  function isPreWhiteSpace(el) {
    if (!el || el.nodeType !== 1) return false;
    var tag = el.tagName ? el.tagName.toUpperCase() : '';
    if (tag === 'PRE') return true;
    var inlineStyle = el.getAttribute ? (el.getAttribute('style') || '') : '';
    if (/white-space\s*:\s*pre(?:-(?:wrap|line))?\b/i.test(inlineStyle)) return true;
    try {
      var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
      if (win && typeof win.getComputedStyle === 'function') {
        var ws = String(win.getComputedStyle(el).whiteSpace || '').toLowerCase().trim();
        if (ws === 'pre' || ws === 'pre-wrap' || ws === 'pre-line') return true;
      }
    } catch (e) {}
    return false;
  }

  function cleanTextWithoutRuby(el, forcePreWs) {
    if (!el) return '';
    var tag = el.tagName ? el.tagName.toUpperCase() : '';
    if (tag === 'META') {
      return norm(el.getAttribute('content') || '');
    }
    var preserveWs = !!forcePreWs || isPreWhiteSpace(el);
    var clone = el.cloneNode(true);
    clone.querySelectorAll('script, style, noscript, button, select').forEach(function (n) { n.remove(); });
    processRubies(clone);
    if (preserveWs) {
      clone.querySelectorAll('br').forEach(function (br) { br.replaceWith('\n'); });
      var preRaw = String(clone.textContent || '')
        .replace(/\u00a0/g, ' ')
        .replace(/[\u200b-\u200d\ufeff]/g, '')
        .replace(/\r\n/g, '\n')
        .replace(/\r/g, '\n');
      return preRaw
        .split('\n')
        .map(function (line) { return line.replace(/[ \t]+/g, ' ').trim(); })
        .join('\n')
        .replace(/\n{3,}/g, '\n\n')
        .trim();
    }
    // 用私用区占位符保留 <br> 显式换行，同时规范化源码缩进换行与多余行内空白
    clone.querySelectorAll('br').forEach(function (br) { br.replaceWith('\uE000'); });
    var raw = String(clone.textContent || '')
      .replace(/\u00a0/g, ' ')
      .replace(/[\u200b-\u200d\ufeff]/g, '')
      .replace(/[\r\n\t ]+/g, ' ');
    var lines = raw.split('\uE000').map(function (line) { return line.trim(); });
    return lines.join('\n').replace(/\n{3,}/g, '\n\n').trim();
  }

  // 与 Kotlin SiteRules.splitGluedParagraphs 100% 一致的智能拆段逻辑
  function splitGluedParagraphs(text) {
    var normalized = String(text || '')
      .replace(/\u00a0/g, ' ')
      .replace(/[\u200b-\u200d\ufeff]/g, '')
      .replace(/\r\n/g, '\n')
      .replace(/\r/g, '\n')
      .trim();
    if (!normalized) return [];

    var segments = normalized
      .split(/\n\s*\n+/)
      .map(function (seg) { return seg.replace(/[ \t]+\n/g, '\n').trim(); })
      .filter(Boolean);

    var out = [];
    for (var i = 0; i < segments.length; i++) {
      var seg = segments[i];
      if (seg.indexOf('\n') === -1) {
        out.push(seg);
        continue;
      }
      var lines = seg
        .split('\n')
        .map(function (l) { return l.trim(); })
        .filter(Boolean);
      if (!lines.length) continue;
      var totalLen = 0;
      for (var j = 0; j < lines.length; j++) totalLen += lines[j].length;
      var avgLen = totalLen / lines.length;
      var isLongSingleBrWall = lines.length >= 4 && (seg.length >= 420 || lines.length >= 8 || avgLen >= 45);
      if (isLongSingleBrWall) {
        for (var k = 0; k < lines.length; k++) out.push(lines[k]);
      } else {
        out.push(lines.join('\n'));
      }
    }
    return out;
  }

  function sanitizeCustomRule(raw) {
    if (!raw || typeof raw !== 'object') return null;
    var clean = {};
    var hasAny = false;
    for (var i = 0; i < RULE_WHITELIST.length; i++) {
      var k = RULE_WHITELIST[i];
      if (!Object.prototype.hasOwnProperty.call(raw, k)) continue;
      var v = raw[k];
      if (RULE_BOOL_KEYS[k]) {
        if (typeof v === 'boolean') {
          clean[k] = v;
          hasAny = true;
        }
      } else if (typeof v === 'string' && v.trim()) {
        clean[k] = v.trim();
        hasAny = true;
      }
    }
    return hasAny ? clean : null;
  }

  function cleanUrlForCompare(raw) {
    try {
      var u = new URL(String(raw || '').replace(/%40/g, '@'), location.href);
      u.hash = '';
      var path = u.pathname.replace(/%40/g, '@');
      if (path.length > 1) path = path.replace(/\/+$/, '');
      u.pathname = path;
      ['confirm_adult', 'view_adult', 'aa_ht', 'fbclid', 'gclid', 'from', 'ref', 'source'].forEach(function (k) {
        u.searchParams.delete(k);
      });
      return u.href.replace(/%40/g, '@');
    } catch (e) { return String(raw || ''); }
  }

  function computeStoryKey(rawUrl) {
    try {
      var u = new URL(String(rawUrl || location.href).replace(/%40/g, '@'), location.href);
      var host = (u.hostname || '').toLowerCase();
      var p = (u.pathname || '/').replace(/%40/g, '@').replace(/\/+$/, '') || '/';
      var m = p.match(/^(\/@[^/]+\/[^/]+)(?:\/\d+.*)?$/);
      if (m) return u.origin + m[1];
      m = p.match(/^(\/works\/\d+)(?:\/(?:chapters|episodes)\/\d+)?$/i);
      if (m) return u.origin + m[1];
      m = p.match(/^(\/fiction\/\d+)(?:\/[^/]+)?(?:\/chapter\/\d+(?:\/[^/]+)?)?$/i);
      if (m) return u.origin + m[1];
      m = p.match(/^(\/s\/\d+)(?:\/\d+(?:\/.*)?)?$/i);
      if (m) return u.origin + m[1];
      m = p.match(/^\/(?:read|series)\/(\d+)/i);
      if (m) return u.origin + '/sh/' + m[1];
      if (/literotica\.com$/i.test(host)) {
        m = p.match(/^\/s\/([a-z0-9-]+?)(?:-(?:ch|chap|chapter|pt|part)-\d+|-\d{1,3})?$/i);
        if (m) return u.origin + '/s/' + m[1];
      }
      m = p.match(/^(.+?)\/(?:ch(?:ap(?:ter)?)?[-_]?)?\d+(?:[-_]\d+)?(?:\.html?)?$/i);
      return u.origin + (m ? m[1] : p);
    } catch (e) { return ''; }
  }

  function isSameStoryUrl(candidate, originUrl) {
    try {
      var cu = new URL(candidate, originUrl || location.href);
      var ou = new URL(originUrl || location.href);
      if (cu.hostname.toLowerCase() !== ou.hostname.toLowerCase()) return false;
      var path = (cu.pathname || '').replace(/%40/g, '@').replace(/\/+$/, '');
      if (STATIC_EXT_RE.test(path) || NON_CHAPTER_PATH_RE.test(path)) return false;
      if (/[?&](?:comment[_-]?page|cpage|reply|sort|order)=/i.test(cu.search)) return false;
      var host = cu.hostname.toLowerCase();
      var origPath = (ou.pathname || '').replace(/%40/g, '@').replace(/\/+$/, '');
      var storyKey = computeStoryKey(ou.href);
      if (/^\/@[^/]+\/[^/]+(?:\/.*)?$/.test(origPath)) {
        return /^\/@[^/]+\/[^/]+\/\d+$/.test(path) && computeStoryKey(cu.href) === storyKey;
      }
      if (computeStoryKey(cu.href) === storyKey) return true;
      if (/literotica\.com$/i.test(host) && /^\/s\/[a-z0-9-]+$/i.test(path)) return true;
      if (/chyoa\.com$/i.test(host) && /^\/chapter\//i.test(path)) return true;
      return false;
    } catch (e) { return false; }
  }

  function detectSiteBrand() {
    var ogSite = document.querySelector('meta[property="og:site_name"]');
    var s = ogSite ? norm(ogSite.getAttribute('content') || '') : '';
    if (s) return s;
    return String(location.hostname || '').replace(/^www\./i, '').split('.')[0] || '';
  }

  function isNavbarHeading(el, siteBrand) {
    if (!el || el.nodeType !== 1) return false;
    if (el.closest('nav, [role="navigation"], [role="banner"], #navbar, .navbar, .site-header, .masthead, .topbar')) return true;
    var txt = norm(el.textContent || '');
    return siteBrand.length >= 3 && txt.toLowerCase() === siteBrand.toLowerCase();
  }

  function matchRule() {
    var host = location.hostname || '';
    var base = null;
    for (var i = 0; i < RULES.length; i++) {
      if (RULES[i].match && RULES[i].match.test(host)) { base = RULES[i]; break; }
    }
    if (!customRule) return base;
    var merged = base ? Object.assign({}, base) : {};
    for (var j = 0; j < RULE_WHITELIST.length; j++) {
      var k = RULE_WHITELIST[j];
      if (Object.prototype.hasOwnProperty.call(customRule, k)) {
        merged[k] = customRule[k];
      }
    }
    // 禁止 customRule 覆盖 match 或 id
    if (base) {
      merged.id = base.id;
      merged.match = base.match;
    } else {
      merged.id = host ? (host.toLowerCase() + '-ai') : 'custom-ai';
    }
    return merged;
  }

  function isNoise(el) {
    if (!el || el.nodeType !== 1) return false;
    var cls = typeof el.className === 'string' ? el.className : '';
    var all = cls + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('role') || '');
    return NOISE_RE.test(all);
  }

  function isSiteChrome(el, boundary) {
    if (!el || el.nodeType !== 1) return false;
    var chrome = el.closest('nav, header, footer, aside, form, ' + OVERLAY_ANCESTOR_SEL + ', [role="navigation"], [role="banner"], [role="contentinfo"], [role="complementary"]');
    if (chrome && (!boundary || boundary.contains(chrome))) return true;
    return isNoise(el);
  }

  function isVisible(el, strict) {
    if (!el) return false;
    if (el.closest && el.closest(OVERLAY_ANCESTOR_SEL)) return false;
    var modalAncestor = el.closest ? el.closest('[id*="modal" i], [class*="modal" i], [class*="popup" i], [role="dialog"]') : null;
    if (modalAncestor && ((modalAncestor.textContent || '').length < 1200)) return false;
    var cur = el;
    while (cur && cur.nodeType === 1) {
      var st = cur.getAttribute('style') || '';
      if (/display\s*:\s*none|visibility\s*:\s*hidden|opacity\s*:\s*0\b|max-height\s*:\s*0\b/i.test(st)) return false;
      cur = cur.parentElement;
    }
    try {
      if (typeof el.checkVisibility === 'function') {
        if (!el.checkVisibility({ checkOpacity: !!strict, checkVisibilityCSS: true })) return false;
      }
      var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
      var cs = win.getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden') return false;
      if (strict) {
        if (parseFloat(cs.opacity) === 0 || parseFloat(cs.fontSize) === 0 || cs.clipPath === 'inset(100%)') return false;
      }
      return true;
    } catch (e) { return true; }
  }

  function queryVisibleByPriorityInRoot(root, selectorGroup, skipSiteNavbar) {
    if (!root || !selectorGroup) return null;
    var siteBrand = skipSiteNavbar ? detectSiteBrand() : '';
    var parts = String(selectorGroup).split(',').map(function (s) { return s.trim(); }).filter(Boolean);
    for (var i = 0; i < parts.length; i++) {
      try {
        var list = root.querySelectorAll(parts[i]);
        for (var j = 0; j < list.length; j++) {
          var el = list[j];
          if (el.tagName && el.tagName.toUpperCase() === 'META') {
            if (norm(el.getAttribute('content') || '')) return el;
            continue;
          }
          if (!isVisible(el, false)) continue;
          if (skipSiteNavbar && isNavbarHeading(el, siteBrand)) continue;
          return el;
        }
      } catch (e) {}
    }
    return null;
  }

  function queryVisibleByPriority(selectorGroup, skipSiteNavbar) {
    return queryVisibleByPriorityInRoot(document, selectorGroup, skipSiteNavbar);
  }

  function unwrapPre(raw) {
    var normalized = String(raw || '').replace(/\u00a0/g, ' ').replace(/\r/g, '');
    var blocks = normalized.split(/\n\s*\n/).map(function (b) { return b.trim(); }).filter(Boolean);
    if (blocks.length < 2) {
      return normalized.split('\n').map(norm).filter(Boolean);
    }
    return blocks.map(function (block) {
      var lines = block.split('\n').map(function (l) { return l.trim(); }).filter(Boolean);
      if (lines.length <= 1) return lines[0] || '';
      var avg = lines.reduce(function (s, l) { return s + l.length; }, 0) / lines.length;
      if (avg >= 35 && avg <= 90) return lines.join(' ').replace(/\s{2,}/g, ' ').trim();
      return lines.join('\n');
    }).filter(Boolean);
  }

  function computeLinkRatio(el, textEff) {
    if (!textEff || textEff <= 0) return 1;
    var links = el.getElementsByTagName('a');
    var linkEff = 0;
    for (var i = 0; i < links.length; i++) {
      linkEff += effectiveTextLength((links[i].textContent || '').trim());
    }
    return Math.min(1, linkEff / textEff);
  }

  function scoreEl(el) {
    var raw = el.textContent || '';
    if (raw.length < 70) return 0;
    var text = norm(raw);
    var effLen = effectiveTextLength(text);
    if (effLen < 200) return 0;
    var linkRatio = computeLinkRatio(el, effLen);
    if (linkRatio > 0.55) return 0;
    var pCount = el.getElementsByTagName('p').length;
    var brCount = el.getElementsByTagName('br').length;
    var punct = (text.match(/[，。！？；：“”‘’「」『』―〜・,.!?;:"'—…]/g) || []).length;
    var punctBonus = Math.min(1.25, 0.65 + (punct / Math.max(1, text.length)) * 12);
    var paraBonus = Math.min(1.3, 0.55 + Math.min(20, pCount + Math.floor(brCount / 2)) * 0.045);
    var tag = el.tagName.toUpperCase();
    var ident = tag + ' ' + (typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '');
    var boost = (tag === 'ARTICLE' || /chapter|story|novel|episode|entry-content|post-content|honbun|userstuff|aa_ht/i.test(ident)) ? 1.28 : (tag === 'MAIN' ? 1.1 : 1);
    return effLen * (1 - linkRatio) * punctBonus * paraBonus * boost;
  }

  // 启发式容器紧致度收缩（最多 3 层），剔除包裹在外层的评论区/推荐栏
  function shrinkContainer(best, strict) {
    var cur = best;
    for (var depth = 0; depth < 3 && cur; depth++) {
      var curEff = effectiveTextLength(norm(cur.textContent || ''));
      if (curEff < 200) break;
      var curLinkRatio = computeLinkRatio(cur, curEff);
      var nextBest = null;
      var nextBestEff = 0;
      var children = cur.children || [];
      for (var i = 0; i < children.length; i++) {
        var ch = children[i];
        var tag = ch.tagName ? ch.tagName.toUpperCase() : '';
        if (tag === 'P' || tag === 'PRE' || tag === 'BLOCKQUOTE' || tag === 'SPAN' || tag === 'A') continue;
        if (isSiteChrome(ch, cur) || !isVisible(ch, strict)) continue;
        var chEff = effectiveTextLength(norm(ch.textContent || ''));
        if (chEff >= curEff * 0.72) {
          var chLinkRatio = computeLinkRatio(ch, chEff);
          if (chLinkRatio <= curLinkRatio + 0.05 && chEff > nextBestEff) {
            nextBest = ch;
            nextBestEff = chEff;
          }
        }
      }
      if (!nextBest) break;
      cur = nextBest;
    }
    return cur;
  }

  function findBestInRoot(root, rule) {
    if (!root || !root.querySelectorAll) return { container: null, score: 0 };
    var strict = !!(rule && rule.strictVisibility);
    if (rule && rule.contentSelector) {
      var explicit = queryVisibleByPriorityInRoot(root, rule.contentSelector, false);
      if (explicit && effectiveTextLength(norm(explicit.textContent || '')) >= 120) {
        return { container: explicit, score: 999999 };
      }
    }
    var candidates = new Set();
    try {
      root.querySelectorAll(HINTS.join(',')).forEach(function (el) { candidates.add(el); });
      var ps = root.querySelectorAll('p, blockquote, pre');
      var step = Math.max(1, Math.ceil(ps.length / 60));
      for (var i = 0; i < Math.min(ps.length, 240); i += step) {
        var parent = ps[i].parentElement;
        if (parent && parent.tagName && !/^(?:BODY|HTML)$/i.test(parent.tagName)) {
          candidates.add(parent);
        }
      }
    } catch (e) {}
    var best = null;
    var bestScore = 0;
    candidates.forEach(function (el) {
      if (isSiteChrome(el) || !isVisible(el, false)) return;
      var s = scoreEl(el);
      if (s > bestScore) { bestScore = s; best = el; }
    });
    if (best) {
      best = shrinkContainer(best, strict);
    }
    return { container: best, score: bestScore };
  }

  function probeOpenShadowRoots(root, out, depth) {
    if (!root || depth > 3 || out.length >= 16) return;
    try {
      var all = root.querySelectorAll('*');
      var limit = Math.min(all.length, 1500);
      for (var i = 0; i < limit && out.length < 16; i++) {
        var sr = all[i].shadowRoot;
        if (sr) {
          out.push(sr);
          probeOpenShadowRoots(sr, out, depth + 1);
        }
      }
    } catch (e) {}
  }

  function findContentContainer(rule) {
    var mainRes = findBestInRoot(document, rule);
    if (mainRes.container && mainRes.score > 0) {
      return mainRes.container;
    }

    // 主文档无合适正文容器时，尝试探测开放 shadowRoot 与同源 iframe
    var bestNested = null;
    var bestNestedScore = 0;

    var shadows = [];
    probeOpenShadowRoots(document, shadows, 0);
    for (var s = 0; s < shadows.length; s++) {
      var sRes = findBestInRoot(shadows[s], rule);
      if (sRes.container && sRes.score > bestNestedScore) {
        bestNested = sRes.container;
        bestNestedScore = sRes.score;
      }
    }

    try {
      var iframes = document.querySelectorAll('iframe');
      for (var f = 0; f < iframes.length && f < 8; f++) {
        try {
          var idoc = iframes[f].contentDocument;
          if (!idoc || !idoc.body) continue;
          var iRes = findBestInRoot(idoc, rule);
          if (iRes.container && iRes.score > bestNestedScore) {
            bestNested = iRes.container;
            bestNestedScore = iRes.score;
          }
        } catch (e) {}
      }
    } catch (e) {}

    return bestNested || document.body;
  }

  function extractPixivMeta() {
    try {
      var meta = document.querySelector('#meta-preload-data');
      if (!meta) return null;
      var data = JSON.parse(meta.getAttribute('content') || meta.textContent || '{}');
      var novels = data && data.novel;
      if (!novels) return null;
      var m = location.pathname.match(/\/novel\/(\d+)/);
      var key = m ? m[1] : (new URLSearchParams(location.search).get('id') || Object.keys(novels)[0]);
      var info = novels[key];
      if (!info || !info.content) return null;
      var paras = String(info.content).replace(/\r/g, '').split(/\n\s*\n/).map(norm).filter(Boolean);
      if (paras.length < 2) paras = String(info.content).replace(/\r/g, '').split('\n').map(norm).filter(Boolean);
      return {
        title: info.title || '',
        author: info.userName || '',
        bookTitle: (info.seriesNavData && info.seriesNavData.title) || info.title || '',
        blocks: paras.map(function (p) { return { type: 'TEXT', text: p, kind: SCENE_BREAK_RE.test(p) ? 'DIVIDER' : 'BODY' }; })
      };
    } catch (e) { return null; }
  }

  function humanizeSlugFromUrl() {
    try {
      var parts = (location.pathname || '').replace(/%40/g, '@').split('/').filter(Boolean);
      var slug = '';
      if (parts.length >= 2 && /^\d+$/.test(parts[parts.length - 1])) {
        slug = parts[parts.length - 2];
      } else if (parts.length >= 2 && parts[0].charAt(0) === '@') {
        slug = parts[1];
      } else {
        slug = parts[parts.length - 1] || '';
      }
      if (!slug || /^\d+$/.test(slug) || slug.length < 2) return '';
      return slug.replace(/[-_]+/g, ' ').replace(/([a-z])([A-Z])/g, '$1 $2').trim();
    } catch (e) { return ''; }
  }

  function extractTitle(rule) {
    var groups = [];
    if (rule && rule.titleSelector) groups.push(rule.titleSelector);
    groups.push('h1.chapter-title, h1.story-title, article h1, main h1, h1, h2');
    for (var i = 0; i < groups.length; i++) {
      var el = queryVisibleByPriority(groups[i], true);
      var t = el ? cleanTextWithoutRuby(el) : '';
      if (t && t.length <= 180 && !AGE_GATE_RE.test(t)) return t;
    }
    return norm(document.title || '').replace(/\s*[|—\-–_·•»]+\s*[^|—\-–_·•»]{1,40}$/, '').trim() || '未命名章节';
  }

  // 跨全网通用书名识别（规则 -> 小说 Meta -> 面包屑/作品根链接 -> 正文双标题 -> og:title/<title> 拆分 -> URL）
  function extractBookTitle(rule, fallbackTitle) {
    var siteBrand = detectSiteBrand();
    if (rule && rule.bookTitleSelector) {
      var el = queryVisibleByPriority(rule.bookTitleSelector, true);
      var bt = el ? cleanTextWithoutRuby(el) : '';
      if (bt && bt.length <= 180 && !AGE_GATE_RE.test(bt)) return bt;
    }

    var novelMeta = document.querySelector('meta[property="og:novel:book_name"], meta[name="book_name"], meta[property="book:title"]');
    if (novelMeta) {
      var nv = norm(novelMeta.getAttribute('content') || '');
      if (nv && nv.length <= 160 && !AGE_GATE_RE.test(nv)) return nv;
    }

    var curClean = cleanUrlForCompare(location.href);
    var storyKey = computeStoryKey(location.href);
    var genericRe = /^(?:story\s+index|table\s+of\s+contents|chapter\s+index|chapter\s+list|index|contents?|toc|story|overview|back|home|top|目录|章节目录|返回书页|返回目录|作品页|目次)$/i;
    if (storyKey && storyKey !== curClean) {
      var anchors = document.querySelectorAll('[aria-label*="breadcrumb" i] a, .breadcrumb a, .breadcrumbs a, article header a[href], main header a[href], header a[href], a[href]');
      for (var i = 0; i < anchors.length; i++) {
        if (!isVisible(anchors[i], false)) continue;
        try {
          var candClean = cleanUrlForCompare(anchors[i].href);
          if (candClean === storyKey) {
            var txt = cleanTextWithoutRuby(anchors[i]);
            if (txt && txt.length >= 2 && txt.length <= 150 &&
                !genericRe.test(txt) &&
                txt.toLowerCase() !== siteBrand.toLowerCase() &&
                !AGE_GATE_RE.test(txt)) {
              return txt;
            }
          }
        } catch (e) {}
      }
    }

    var headerRoot = document.querySelector('article header, main header, article, main');
    if (headerRoot) {
      var h1s = headerRoot.querySelectorAll('h1');
      var h2s = headerRoot.querySelectorAll('h2');
      var visH1 = null;
      var visH2 = null;
      for (var a = 0; a < h1s.length; a++) {
        if (isVisible(h1s[a], false) && !isNavbarHeading(h1s[a], siteBrand)) { visH1 = h1s[a]; break; }
      }
      for (var b = 0; b < h2s.length; b++) {
        if (isVisible(h2s[b], false)) { visH2 = h2s[b]; break; }
      }
      if (visH1 && visH2) {
        var h1Txt = cleanTextWithoutRuby(visH1);
        var h2Txt = cleanTextWithoutRuby(visH2);
        if (h1Txt && h2Txt && h1Txt !== h2Txt && !CHAPTER_HEADING_RE.test(h1Txt) && !AGE_GATE_RE.test(h1Txt)) {
          return h1Txt;
        }
      }
    }

    var og = document.querySelector('meta[property="og:title"], meta[name="twitter:title"]');
    var rawCandidates = [og ? (og.getAttribute('content') || '') : '', document.title || ''];
    for (var c = 0; c < rawCandidates.length; c++) {
      var rc = norm(rawCandidates[c]);
      if (!rc || AGE_GATE_RE.test(rc)) continue;
      var segs = rc.split(/\s+(?:[|—–\-]|::|»|«)\s+/).map(norm).filter(function (s) {
        return s && s.toLowerCase() !== siteBrand.toLowerCase() && !AGE_GATE_RE.test(s);
      });
      if (segs.length === 1 && !CHAPTER_HEADING_RE.test(segs[0])) return segs[0];
      if (segs.length >= 2) {
        for (var k = 0; k < segs.length; k++) {
          if (segs[k].toLowerCase() !== String(fallbackTitle || '').toLowerCase() && !CHAPTER_HEADING_RE.test(segs[k])) {
            return segs[k];
          }
        }
      }
    }

    if (fallbackTitle && !CHAPTER_HEADING_RE.test(fallbackTitle) && !AGE_GATE_RE.test(fallbackTitle)) return fallbackTitle;
    return humanizeSlugFromUrl() || fallbackTitle;
  }

  function extractAuthor(rule) {
    if (rule && rule.authorSelector) {
      var el = queryVisibleByPriority(rule.authorSelector, false);
      var a = el ? cleanTextWithoutRuby(el) : '';
      if (a && a.length <= 100) return a;
    }
    var metaAuthor = document.querySelector('meta[property="og:novel:author"], meta[name="author"], meta[property="book:author"]');
    if (metaAuthor) {
      var ma = norm(metaAuthor.getAttribute('content') || '');
      if (ma && ma.length <= 80) return ma;
    }
    var relAuthor = queryVisibleByPriority('a[rel="author"], [itemprop="author"]', false);
    if (relAuthor) {
      var ra = cleanTextWithoutRuby(relAuthor);
      if (ra && ra.length <= 80) return ra;
    }
    var m = location.pathname.replace(/%40/g, '@').match(/^(\/@[^/]+)/);
    if (m) {
      var authorPrefix = m[1];
      var link = document.querySelector('a[href="' + authorPrefix + '"], a[href="' + authorPrefix + '/"]');
      var name = link ? cleanTextWithoutRuby(link) : '';
      if (name && name.length <= 80) return name;
      return authorPrefix.slice(2);
    }
    return location.hostname || '';
  }

  function detectVisibleAgeGate() {
    var gateEl = document.querySelector('#age-verification, [id*="age-gate" i], [class*="age-gate" i], [id*="adult-gate" i]');
    if (gateEl) {
      var st = gateEl.getAttribute('style') || '';
      if (!/display\s*:\s*none|visibility\s*:\s*hidden/i.test(st)) {
        try {
          var cs = getComputedStyle(gateEl);
          if (cs.display !== 'none' && cs.visibility !== 'hidden') return true;
        } catch (e) {}
      }
    }
    var headings = document.querySelectorAll('h1, h2');
    for (var i = 0; i < headings.length; i++) {
      if (isVisible(headings[i], false) && AGE_GATE_RE.test(norm(headings[i].textContent || ''))) {
        return true;
      }
    }
    return false;
  }

  function findNextIntraPage(rule) {
    try {
      var baseUri = new URL(location.href);
      var basePath = baseUri.pathname.replace(/\/+$/, '');
      var curPage = parseInt(baseUri.searchParams.get('page') || '1', 10) || 1;
      var curClean = cleanUrlForCompare(location.href);

      var checkCand = function (rawHref, strictPlusOne) {
        if (!rawHref || /^(?:javascript:|mailto:|tel:|#)/i.test(String(rawHref).trim())) return null;
        try {
          var nextUri = new URL(rawHref, location.href);
          if (!/^https?:$/i.test(nextUri.protocol)) return null;
          if (nextUri.hostname.toLowerCase() !== baseUri.hostname.toLowerCase()) return null;
          var clean = cleanUrlForCompare(nextUri.href);
          if (clean === curClean) return null;
          var nextPath = nextUri.pathname.replace(/\/+$/, '');
          var np = parseInt(nextUri.searchParams.get('page') || '0', 10) || 0;
          if (nextPath === basePath && (strictPlusOne ? np === curPage + 1 : np > curPage)) {
            return clean;
          }
          if (!strictPlusOne && rule && rule.nextPageSelector) {
            if (np > curPage || /[?&](?:p|pg|page)=\d+/i.test(nextUri.search)) {
              return clean;
            }
          }
        } catch (e) {}
        return null;
      };

      if (rule && rule.nextPageSelector) {
        var parts = String(rule.nextPageSelector).split(',').map(function (s) { return s.trim(); }).filter(Boolean);
        for (var i = 0; i < parts.length; i++) {
          try {
            var els = document.querySelectorAll(parts[i]);
            for (var j = 0; j < els.length; j++) {
              var hit = checkCand(els[j].getAttribute('href') || els[j].href, false);
              if (hit) return hit;
            }
          } catch (e) {}
        }
      }

      var pageLinks = document.querySelectorAll('a[href*="page="]');
      for (var k = 0; k < pageLinks.length; k++) {
        var hit2 = checkCand(pageLinks[k].getAttribute('href') || pageLinks[k].href, true);
        if (hit2) return hit2;
      }
    } catch (e) {}
    return null;
  }

  function findLink(rule, dir) {
    var curClean = cleanUrlForCompare(location.href);
    var curHost = (location.hostname || '').toLowerCase();
    var skipIntraPage = dir === 'next' && !!(rule && rule.multiPageChapter);

    var isValidCand = function (rawHref) {
      if (!rawHref || /^(?:javascript:|mailto:|tel:|#)/i.test(String(rawHref).trim())) return null;
      try {
        var u = new URL(rawHref, location.href);
        if (!/^https?:$/i.test(u.protocol)) return null;
        if (u.hostname.toLowerCase() !== curHost) return null;
        if (skipIntraPage && u.searchParams.has('page')) return null;
        var clean = cleanUrlForCompare(u.href);
        if (clean === curClean) return null;
        return u.href;
      } catch (e) { return null; }
    };

    var sel = dir === 'next' ? (rule && rule.nextChapterSelector) : (rule && rule.prevChapterSelector);
    if (sel) {
      var parts = String(sel).split(',').map(function (s) { return s.trim(); }).filter(Boolean);
      for (var p = 0; p < parts.length; p++) {
        try {
          var els = document.querySelectorAll(parts[p]);
          for (var j = 0; j < els.length; j++) {
            var hit = isValidCand(els[j].getAttribute('href') || els[j].href);
            if (hit) return hit;
          }
        } catch (e) {}
      }
    }

    var rels = document.querySelectorAll('a[rel~="' + dir + '"], link[rel~="' + dir + '"]');
    for (var r = 0; r < rels.length; r++) {
      var relHit = isValidCand(rels[r].getAttribute('href') || rels[r].href);
      if (relHit && isSameStoryUrl(relHit, location.href)) return relHit;
    }

    var re = dir === 'next' ? NEXT_TEXT_RE : PREV_TEXT_RE;
    var links = document.querySelectorAll('a[href]');
    for (var i = 0; i < links.length; i++) {
      var aEl = links[i];
      if (aEl.closest && aEl.closest('[id*="comment" i], [class*="comment" i], [id*="recommend" i], [class*="recommend" i], [id*="related" i], [class*="related" i], aside')) {
        continue;
      }
      var txt = norm(aEl.textContent || '').replace(/\s+/g, ' ');
      if (re.test(txt)) {
        var txtHit = isValidCand(aEl.getAttribute('href') || aEl.href);
        if (txtHit && isSameStoryUrl(txtHit, location.href)) return txtHit;
      }
    }

    var numMatch = location.pathname.replace(/%40/g, '@').replace(/\/+$/, '').match(/^(.*?(?:\/|[-_]))(\d+)(\.html?)?$/i);
    if (numMatch) {
      var prefix = numMatch[1];
      var suffix = numMatch[3] || '';
      var targetNum = parseInt(numMatch[2], 10) + (dir === 'next' ? 1 : -1);
      if (targetNum >= 1) {
        var padded = String(targetNum).padStart(numMatch[2].length, '0');
        var unpadded = String(targetNum);
        for (var k = 0; k < links.length; k++) {
          var cand = isValidCand(links[k].getAttribute('href') || links[k].href);
          if (!cand || !isSameStoryUrl(cand, location.href)) continue;
          try {
            var cu = new URL(cand);
            var cp = cu.pathname.replace(/%40/g, '@').replace(/\/+$/, '');
            if (cu.origin === location.origin && (cp === prefix + unpadded + suffix || cp === prefix + padded + suffix)) {
              return cand;
            }
          } catch (e) {}
        }
      }
    }
    return null;
  }

  function firstSrcFromSrcset(srcset) {
    if (!srcset) return '';
    var parts = String(srcset).split(',');
    for (var i = 0; i < parts.length; i++) {
      var cand = parts[i].trim().split(/\s+/)[0];
      if (cand) return cand;
    }
    return '';
  }

  function isPlaceholderImgSrc(src) {
    if (!src) return true;
    if (/^data:image\/(?:svg\+xml|svg|gif)/i.test(src)) return true;
    if (/(?:^|\/)(?:blank|spacer|transparent|placeholder|loading|spinner|grey|gray|pixel|1x1)\.(?:gif|png|jpg|jpeg|webp|svg)(?:$|\?)/i.test(src)) return true;
    return false;
  }

  function resolveImageSrc(el) {
    var candidates = [
      el.getAttribute('data-original'),
      el.getAttribute('data-lazy-src'),
      el.getAttribute('data-src'),
      el.getAttribute('data-echo'),
      firstSrcFromSrcset(el.getAttribute('data-srcset') || el.getAttribute('srcset')),
      el.currentSrc,
      el.getAttribute('src')
    ];
    var baseHref = (el.ownerDocument && el.ownerDocument.baseURI) || location.href;
    for (var i = 0; i < candidates.length; i++) {
      var c = String(candidates[i] || '').trim();
      if (!c || isPlaceholderImgSrc(c)) continue;
      try {
        return new URL(c, baseHref).href;
      } catch (e) {}
    }
    return '';
  }

  function isBoundaryMetaParagraph(text, index, total) {
    var nearStart = index < 8;
    var nearEnd = index >= Math.max(0, total - 5);
    if (!nearStart && !nearEnd) return false;
    var clean = norm(text);
    if (clean.length > 220) return false;
    if (nearStart) {
      if (/^(?:disclaimer|copyright|legal\s+notice|archive\s+notes?|author'?s?\s+notes?|intro\s*comments?|synopsis|summary|tags?|codes?|categories|warnings?|author|written\s+by|posted(?:\s+on)?|published(?:\s+on)?|updated(?:\s+on)?|date|words?|word\s+count|length|rating|chapters?|作者|字[数數]|发[布佈]时间|更新时间|日期|标[签籤]|简介)\s*[:：\-—]/i.test(clean)) {
        return true;
      }
      if (/^copyright\s+(?:©|\(c\)|\d{4}|by\b)/i.test(clean)) return true;
      if (/^(?:\d{4}[-/.年]\d{1,2}[-/.月]\d{1,2}日?|\d{1,3}(?:,\d{3})*\s*(?:words?|字|文字))$/i.test(clean)) return true;
      if (clean.length <= 75 &&
          /^by\s+[A-Za-z0-9_@.\-' ]+$/i.test(clean) &&
          !/^by\s+(?:the|then|now|far|all|some|any|most|no|this|that|these|those|my|his|her|our|their|its|morning|night|noon|evening|midnight|dawn|dusk|time|way)\b/i.test(clean)) {
        return true;
      }
    }
    if (nearEnd) {
      if (clean.length <= 120 && /^(?:end\s+of\s+(?:part|chapter|book)|to\s+be\s+continued\.{0,3}|send\s+feedback\s+to\b|comments?\s+and\s+feedback\b|return\s+to\s+(?:index|top|story)|posted(?:\s+on)?\s*[:：]|updated(?:\s+on)?\s*[:：]|words?\s*[:：]|字[数數]\s*[:：]|作者有[话話]说)/i.test(clean)) {
        return true;
      }
    }
    return false;
  }

  var PHRASING_TAGS = {
    SPAN: true, A: true, B: true, I: true, EM: true, STRONG: true, U: true, S: true,
    SUB: true, SUP: true, RUBY: true, FONT: true, SMALL: true, BIG: true, MARK: true,
    DEL: true, INS: true, WBR: true, ABBR: true, CITE: true, CODE: true, Q: true
  };

  // 安全探测并（在 attachInlineIds=true 时）包裹纯 <br> 或 white-space: pre/pre-wrap/pre-line 分隔的段落
  function extractBrSegments(container, attachInlineIds) {
    if (!container || container === document.body || container === document.documentElement) return null;
    var isPreWs = isPreWhiteSpace(container);
    var hasBr = container.querySelectorAll('br').length >= 1;
    var hasNl = isPreWs && /[\r\n]/.test(container.textContent || '');
    if (!hasBr && !hasNl) return null;

    var doc = container.ownerDocument || document;
    var rawChildren = Array.prototype.slice.call(container.childNodes);
    // 仅在直接子节点全部为纯行内/文本/<br>/<hr> 节点时安全包裹
    for (var i = 0; i < rawChildren.length; i++) {
      var n = rawChildren[i];
      if (n.nodeType === 3 || n.nodeType === 8) continue;
      if (n.nodeType === 1) {
        var tn = n.tagName.toUpperCase();
        if (tn === 'BR' || tn === 'HR' || PHRASING_TAGS[tn]) continue;
      }
      return null;
    }

    // 兼容 pre/pre-wrap/pre-line 文本节点多段：仅 attachInlineIds=true 时拆分真实 DOM，分析/精读在克隆节点试算不改 DOM
    var workContainer = (isPreWs && !attachInlineIds) ? container.cloneNode(true) : container;
    var didSplitLiveText = false;
    if (isPreWs) {
      var preNodes = Array.prototype.slice.call(workContainer.childNodes);
      for (var ti = 0; ti < preNodes.length; ti++) {
        var textNode = preNodes[ti];
        if (textNode.nodeType === 3 && textNode.nodeValue && /[\r\n]/.test(textNode.nodeValue)) {
          var pieces = textNode.nodeValue.split(/(\r?\n|\r)/);
          if (pieces.length > 1) {
            var frag = doc.createDocumentFragment();
            for (var pi = 0; pi < pieces.length; pi++) {
              if (pieces[pi]) frag.appendChild(doc.createTextNode(pieces[pi]));
            }
            textNode.parentNode.replaceChild(frag, textNode);
            if (attachInlineIds) didSplitLiveText = true;
          }
        }
      }
    }
    var children = Array.prototype.slice.call(workContainer.childNodes);

    var isLineBreakNode = function (node) {
      if (!node) return false;
      if (node.nodeType === 1 && node.tagName.toUpperCase() === 'BR') return true;
      if (isPreWs && node.nodeType === 3 && /^(?:\r?\n|\r)$/.test(node.nodeValue || '')) return true;
      return false;
    };

    var measureRunText = function (nodes) {
      var tmp = doc.createElement('div');
      for (var k = 0; k < nodes.length; k++) tmp.appendChild(nodes[k].cloneNode(true));
      return cleanTextWithoutRuby(tmp, isPreWs);
    };

    var buildRunsFromList = function (nodeList, splitOnSingleBr) {
      var runs = [];
      var cur = [];
      var pendingAfterBr = [];
      var brStreak = 0;
      var flush = function () {
        if (!cur.length) return;
        var txt = measureRunText(cur);
        if (txt) {
          runs.push({ type: 'TEXT', text: txt, kind: SCENE_BREAK_RE.test(txt) ? 'DIVIDER' : 'BODY', nodes: cur.slice() });
        }
        cur = [];
      };
      for (var idx = 0; idx < nodeList.length; idx++) {
        var node = nodeList[idx];
        if (node.nodeType === 8) continue;
        if (node.nodeType === 1 && node.tagName.toUpperCase() === 'HR') {
          flush();
          pendingAfterBr = [];
          brStreak = 0;
          runs.push({ type: 'TEXT', text: '✦  ✦  ✦', kind: 'DIVIDER', nodes: null });
          continue;
        }
        if (isLineBreakNode(node)) {
          brStreak++;
          if (splitOnSingleBr || brStreak >= 2) {
            flush();
            pendingAfterBr = [];
          } else {
            pendingAfterBr.push(node);
          }
          continue;
        }
        if (node.nodeType === 3 && !String(node.nodeValue || '').trim()) {
          if (brStreak > 0) {
            if (brStreak === 1 && !splitOnSingleBr) pendingAfterBr.push(node);
            continue;
          }
          if (cur.length) cur.push(node);
          continue;
        }
        if (brStreak === 1 && !splitOnSingleBr && cur.length && pendingAfterBr.length) {
          // 保留段内单 <br> / 单换行
          for (var p = 0; p < pendingAfterBr.length; p++) {
            cur.push(pendingAfterBr[p]);
          }
        }
        pendingAfterBr = [];
        brStreak = 0;
        cur.push(node);
      }
      flush();
      return runs;
    };

    var chosen = buildRunsFromList(children, false);
    // 若双换行拆分后的某个子段本身仍是超长单换行正文墙，仅对该子段继续按单换行拆开
    var refined = [];
    for (var ri = 0; ri < chosen.length; ri++) {
      var run = chosen[ri];
      if (run.nodes && run.kind !== 'DIVIDER' && splitGluedParagraphs(run.text).length >= 2) {
        var subRuns = buildRunsFromList(run.nodes, true);
        if (subRuns.length >= 2) {
          for (var sri = 0; sri < subRuns.length; sri++) refined.push(subRuns[sri]);
          continue;
        }
      }
      refined.push(run);
    }
    chosen = refined;

    var nonDivCount = chosen.filter(function (r) { return r.kind !== 'DIVIDER'; }).length;
    if (nonDivCount < 2) {
      chosen = buildRunsFromList(children, true);
      nonDivCount = chosen.filter(function (r) { return r.kind !== 'DIVIDER'; }).length;
    }
    if (nonDivCount < 2) {
      if (didSplitLiveText && typeof container.normalize === 'function') {
        try { container.normalize(); } catch (e) {}
      }
      return null;
    }

    return chosen.map(function (r) {
      return {
        block: { type: 'TEXT', text: r.text, kind: r.kind, mountable: !!(r.nodes && r.kind !== 'DIVIDER') },
        hostEl: null,
        wrapNodes: (attachInlineIds && r.nodes && r.kind !== 'DIVIDER') ? r.nodes : null
      };
    });
  }

  function extractBlocksFromContainer(container, rule, attachInlineIds) {
    var strict = !!(rule && rule.strictVisibility);
    var entries = [];
    var usedLeafDivs = false;

    var pushElementEntries = function (el, tag, allowHeading) {
      var text = cleanTextWithoutRuby(el);
      if (!text) return 0;
      var parts = splitGluedParagraphs(text);
      if (!parts.length) return 0;

      if (parts.length >= 2) {
        var segs = extractBrSegments(el, attachInlineIds);
        if (!segs) {
          var sigChildren = [];
          for (var sc = 0; sc < el.childNodes.length; sc++) {
            var cn = el.childNodes[sc];
            if (cn.nodeType === 8) continue;
            if (cn.nodeType === 3 && !String(cn.nodeValue || '').trim()) continue;
            sigChildren.push(cn);
          }
          if (sigChildren.length === 1 && sigChildren[0].nodeType === 1) {
            var onlyTag = sigChildren[0].tagName.toUpperCase();
            if (PHRASING_TAGS[onlyTag] && onlyTag !== 'RUBY' && onlyTag !== 'A') {
              segs = extractBrSegments(sigChildren[0], attachInlineIds);
            }
          }
        }
        if (segs && segs.length >= 2) {
          for (var si = 0; si < segs.length; si++) {
            entries.push(segs[si]);
          }
          return segs.length;
        }
        if (!attachInlineIds) {
          for (var pi = 0; pi < parts.length; pi++) {
            var pt = parts[pi];
            var pk = SCENE_BREAK_RE.test(pt) ? 'DIVIDER' : 'BODY';
            entries.push({
              block: { type: 'TEXT', text: pt, kind: pk, mountable: false },
              hostEl: null
            });
          }
          return parts.length;
        }
        var fbKind = SCENE_BREAK_RE.test(text) ? 'DIVIDER' : 'BODY';
        entries.push({
          block: { type: 'TEXT', text: text, kind: fbKind, mountable: fbKind !== 'DIVIDER' },
          hostEl: fbKind !== 'DIVIDER' ? el : null
        });
        return 1;
      }

      var singleText = parts[0];
      var kind = SCENE_BREAK_RE.test(singleText)
        ? 'DIVIDER'
        : (allowHeading && /^H[1-6]|CENTER$/.test(tag) ? 'HEADING' : 'BODY');
      entries.push({
        block: { type: 'TEXT', text: singleText, kind: kind, mountable: kind !== 'DIVIDER' },
        hostEl: kind !== 'DIVIDER' ? el : null
      });
      return 1;
    };

    var nodeSel = 'p, center, blockquote, pre, li, hr, img, h1, h2, h3, h4, h5, h6';
    var els = Array.prototype.slice.call(container.querySelectorAll(nodeSel));

    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (el.closest('.yiyue-inline-trans')) continue;
      if (isSiteChrome(el, container) || !isVisible(el, strict)) continue;
      var tag = el.tagName.toUpperCase();

      if (tag === 'IMG') {
        var src = resolveImageSrc(el);
        if (!src) continue;
        var rect = el.getBoundingClientRect();
        var natW = el.naturalWidth || 0;
        var natH = el.naturalHeight || 0;
        if ((rect.width > 0 && rect.width < 60) || (rect.height > 0 && rect.height < 60)) continue;
        if ((natW > 0 && natW < 60) || (natH > 0 && natH < 60)) continue;
        var attrW = parseInt(el.getAttribute('width') || '0', 10);
        var attrH = parseInt(el.getAttribute('height') || '0', 10);
        if ((attrW > 0 && attrW < 60) || (attrH > 0 && attrH < 60)) continue;
        var imgCls = typeof el.className === 'string' ? el.className : '';
        if (/avatar|emoji|icon|badge|logo|pixel|tracker|spacer|placeholder/i.test(src + ' ' + imgCls + ' ' + (el.getAttribute('alt') || ''))) continue;
        entries.push({
          block: { type: 'IMAGE', url: src, caption: norm(el.getAttribute('alt') || '') || null, mountable: false },
          hostEl: null
        });
        continue;
      }

      if (tag === 'HR') {
        entries.push({
          block: { type: 'TEXT', text: '✦  ✦  ✦', kind: 'DIVIDER', mountable: false },
          hostEl: null
        });
        continue;
      }

      if (tag === 'PRE' && ((rule && rule.unwrapPre) || (el.textContent || '').length > 500)) {
        var preParas = unwrapPre(el.textContent || '');
        for (var j = 0; j < preParas.length; j++) {
          entries.push({
            block: { type: 'TEXT', text: preParas[j], kind: SCENE_BREAK_RE.test(preParas[j]) ? 'DIVIDER' : 'BODY', mountable: false },
            hostEl: null
          });
        }
        continue;
      }

      try {
        if (el.querySelector('p, blockquote, pre, h1, h2, h3, h4, h5, h6')) continue;
      } catch (e) {}

      pushElementEntries(el, tag, true);
    }

    // 兼容用叶子 <div> 作为段落的网站（同时支持原地直译挂载与单 div 多段拆解）
    if (entries.filter(function (e) { return e.block.type === 'TEXT'; }).length < 2) {
      var divs = Array.prototype.slice.call(container.querySelectorAll('div'));
      var divAdded = 0;
      for (var d = 0; d < divs.length; d++) {
        var divEl = divs[d];
        if (divEl === container || divEl.closest('.yiyue-inline-trans')) continue;
        if (isSiteChrome(divEl, container) || !isVisible(divEl, strict)) continue;
        if (divEl.querySelector('div, p, section, article, blockquote, pre, ul, ol, table')) continue;
        divAdded += pushElementEntries(divEl, 'DIV', false);
      }
      if (divAdded >= 2) usedLeafDivs = true;
    }

    // 纯 <br> 分隔降级：优先安全包裹可挂载行内片段，无法安全包裹时诚实标记 mountable=false
    if (entries.filter(function (e) { return e.block.type === 'TEXT'; }).length < 2) {
      var brEntries = extractBrSegments(container, attachInlineIds);
      if (brEntries && brEntries.length >= 2) {
        entries = brEntries;
      } else {
        var clone = container.cloneNode(true);
        clone.querySelectorAll('script, style, noscript, nav, aside, footer, form, button, select, ' + OVERLAY_ANCESTOR_SEL).forEach(function (n) { n.remove(); });
        processRubies(clone);
        clone.querySelectorAll('br').forEach(function (br) { br.replaceWith('\n'); });
        clone.querySelectorAll('hr').forEach(function (hr) { hr.replaceWith('\n\n✦  ✦  ✦\n\n'); });
        var rawText = (rule && rule.unwrapPre) ? unwrapPre(clone.textContent || '').join('\n\n') : (clone.textContent || '');
        var split = rawText.replace(/\r/g, '').split(/\n\s*\n/).map(norm).filter(Boolean);
        if (split.length < 2) split = rawText.replace(/\r/g, '').split('\n').map(norm).filter(Boolean);
        if (split.length >= 2) {
          entries = split.map(function (p) {
            return {
              block: { type: 'TEXT', text: p, kind: SCENE_BREAK_RE.test(p) ? 'DIVIDER' : 'BODY', mountable: false },
              hostEl: null
            };
          });
        }
      }
    }

    // 补齐 metaFilter：过滤首尾常见作者/字数/日期元信息短段
    if (rule && rule.metaFilter && entries.length > 0) {
      var total = entries.length;
      var kept = [];
      for (var m = 0; m < total; m++) {
        var b = entries[m].block;
        if (b.type === 'TEXT' && b.kind === 'BODY' && isBoundaryMetaParagraph(b.text, m, total)) {
          continue;
        }
        kept.push(entries[m]);
      }
      entries = kept;
    }

    // 仅在过滤完成后统一分配连续索引并（按需）挂载 DOM 节点
    var doc = container.ownerDocument || document;
    var blocks = [];
    var hostEls = [];
    for (var idx = 0; idx < entries.length; idx++) {
      var ent = entries[idx];
      var hostEl = ent.hostEl;
      if (attachInlineIds && !hostEl && ent.wrapNodes && ent.wrapNodes.length > 0) {
        try {
          var firstNode = ent.wrapNodes[0];
          if (firstNode && firstNode.parentNode) {
            var wrapSpan = doc.createElement('span');
            wrapSpan.className = 'yiyue-br-wrap yiyue-br-seg';
            firstNode.parentNode.insertBefore(wrapSpan, firstNode);
            for (var wn = 0; wn < ent.wrapNodes.length; wn++) {
              if (ent.wrapNodes[wn].parentNode === wrapSpan.parentNode) {
                wrapSpan.appendChild(ent.wrapNodes[wn]);
              }
            }
            hostEl = wrapSpan;
          }
        } catch (e) {
          hostEl = null;
        }
      }
      if (attachInlineIds && hostEl) {
        hostEl.setAttribute('data-yiyue-idx', String(idx));
      }
      blocks.push(ent.block);
      hostEls.push(hostEl || null);
    }

    return { blocks: blocks, hostEls: hostEls, usedLeafDivs: usedLeafDivs };
  }

  function extractBestBlocks(rule, attachInlineIds) {
    var container = findContentContainer(rule);
    var res = container ? extractBlocksFromContainer(container, rule, attachInlineIds) : { blocks: [], hostEls: [], usedLeafDivs: false };
    var textCount = res.blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; }).length;
    if (textCount < 2 && rule && rule.contentSelector) {
      var fallback = findContentContainer(null);
      if (fallback && fallback !== container) {
        if (attachInlineIds) {
          clearContainerInlineMarks(container);
        }
        var fbRes = extractBlocksFromContainer(fallback, rule, attachInlineIds);
        if (fbRes.blocks.length > res.blocks.length) {
          container = fallback;
          res = fbRes;
        }
      }
    }
    return { container: container, blocks: res.blocks, hostEls: res.hostEls, usedLeafDivs: res.usedLeafDivs };
  }

  function injectInlineStyleIntoRoot(target) {
    if (!target) return;
    try {
      var existing = target.getElementById ? target.getElementById(INLINE_STYLE_ID) : target.querySelector('#' + INLINE_STYLE_ID);
      if (existing) {
        if (existing.textContent !== INLINE_STYLE_CSS) existing.textContent = INLINE_STYLE_CSS;
        return;
      }
      var doc = target.ownerDocument || (target.nodeType === 9 ? target : document);
      var styleEl = doc.createElement('style');
      styleEl.id = INLINE_STYLE_ID;
      styleEl.textContent = INLINE_STYLE_CSS;
      if (target.nodeType === 9) {
        (target.head || target.documentElement).appendChild(styleEl);
      } else {
        target.appendChild(styleEl);
      }
    } catch (e) {}
  }

  function ensureInlineStyle(container) {
    injectInlineStyleIntoRoot(document);
    if (container) {
      try {
        var rootNode = typeof container.getRootNode === 'function' ? container.getRootNode() : container.ownerDocument;
        if (rootNode && rootNode !== document) {
          injectInlineStyleIntoRoot(rootNode);
        }
      } catch (e) {}
    }
  }

  function shouldMountInside(host) {
    if (!host || host.nodeType !== 1) return false;
    var tag = host.tagName ? host.tagName.toUpperCase() : '';
    if (tag === 'LI') return true;
    var parent = host.parentElement;
    if (parent) {
      try {
        var win = (parent.ownerDocument && parent.ownerDocument.defaultView) || window;
        var disp = (win.getComputedStyle(parent).display || '').toLowerCase();
        if (disp.indexOf('flex') !== -1 || disp.indexOf('grid') !== -1) return true;
      } catch (e) {}
    }
    return false;
  }

  function upsertInlineBox(host, idx, text, isPreview, viaBackup) {
    if (!host) return;
    var key = String(idx);
    var inside = shouldMountInside(host);
    var box = _inlineBoxes[key];
    if (box && !box.isConnected) {
      box = null;
    }
    if (!box) {
      if (inside) {
        var ch = host.children;
        for (var i = ch.length - 1; i >= 0; i--) {
          if (ch[i].classList && ch[i].classList.contains('yiyue-inline-trans') && ch[i].getAttribute('data-for') === key) {
            box = ch[i];
            break;
          }
        }
      } else {
        var sib = host.nextElementSibling;
        if (sib && sib.classList && sib.classList.contains('yiyue-inline-trans') && sib.getAttribute('data-for') === key) {
          box = sib;
        }
      }
    }
    if (!box) {
      var doc = host.ownerDocument || document;
      box = doc.createElement('div');
      box.setAttribute('data-for', key);
      if (inside) {
        host.appendChild(box);
      } else {
        host.insertAdjacentElement('afterend', box);
      }
      _inlineBoxes[key] = box;
    }
    var cls = 'yiyue-inline-trans';
    if (viaBackup) cls += ' yiyue-inline-trans--backup';
    if (isPreview) cls += ' yiyue-inline-trans--preview';
    if (inside) cls += ' yiyue-inline-trans--inside';
    if (box.className !== cls) box.className = cls;
    if (box.textContent !== text) box.textContent = text;
  }

  function clearContainerInlineMarks(root) {
    if (!root || !root.querySelectorAll) return;
    try {
      root.querySelectorAll('.yiyue-inline-trans').forEach(function (el) { el.remove(); });
      root.querySelectorAll('[data-yiyue-idx]').forEach(function (el) { el.removeAttribute('data-yiyue-idx'); });
      var parentsToNormalize = [];
      root.querySelectorAll('.yiyue-br-wrap, .yiyue-br-seg').forEach(function (wrap) {
        var p = wrap.parentNode;
        if (!p) return;
        while (wrap.firstChild) p.insertBefore(wrap.firstChild, wrap);
        p.removeChild(wrap);
        if (parentsToNormalize.indexOf(p) === -1) parentsToNormalize.push(p);
      });
      for (var i = 0; i < parentsToNormalize.length; i++) {
        try {
          if (typeof parentsToNormalize[i].normalize === 'function') {
            parentsToNormalize[i].normalize();
          }
        } catch (e) {}
      }
    } catch (e) {}
  }

  function describeEl(el) {
    if (!el) return '';
    var cls = typeof el.className === 'string'
      ? el.className.trim().split(/\s+/).filter(Boolean).slice(0, 3).map(function (c) { return '.' + c; }).join('')
      : '';
    return el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + cls;
  }

  window.__YiYue = {
    __version: '1.4',

    setBuiltinRules: function (jsonStr) {
      try {
        var arr = typeof jsonStr === 'string' ? JSON.parse(jsonStr) : jsonStr;
        if (!Array.isArray(arr)) return;
        var compiled = [];
        for (var i = 0; i < arr.length; i++) {
          var item = arr[i];
          if (!item || typeof item !== 'object' || !item.hostPattern) continue;
          try {
            var copy = Object.assign({}, item);
            copy.match = new RegExp(item.hostPattern, 'i');
            compiled.push(copy);
          } catch (e) {}
        }
        RULES = compiled;
      } catch (e) {}
    },

    setCustomRule: function (jsonStr) {
      try {
        var parsed = jsonStr ? (typeof jsonStr === 'string' ? JSON.parse(jsonStr) : jsonStr) : null;
        customRule = sanitizeCustomRule(parsed);
      } catch (e) {
        customRule = null;
      }
    },

    analyze: function () {
      var rule = matchRule();
      if (rule && rule.metaContent) {
        var px = extractPixivMeta();
        if (px && px.blocks.length >= 1) {
          // 诚实检查 DOM 实际可挂载段落数：若 Pixiv 仅从 #meta-preload-data 拿到正文但 DOM 无可挂载段落，supportsInline 必须为 false
          var domExtracted = extractBestBlocks(rule, false);
          var domMountable = domExtracted.blocks.filter(function (b) {
            return b.type === 'TEXT' && b.kind !== 'DIVIDER' && b.mountable;
          }).length;
          return JSON.stringify({
            isNovelChapter: true,
            title: px.title,
            bookTitle: px.bookTitle || px.title,
            paragraphCount: px.blocks.length,
            siteRuleId: rule.id,
            supportsInline: domMountable >= 2,
            isAgeGate: false
          });
        }
      }
      var title = extractTitle(rule);
      var bookTitle = extractBookTitle(rule, title);
      var extracted = extractBestBlocks(rule, false);
      var textBlocks = extracted.blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; });
      var mountableCount = textBlocks.filter(function (b) { return !!b.mountable; }).length;
      var totalEffChars = textBlocks.reduce(function (s, b) { return s + effectiveTextLength(b.text); }, 0);
      var ok = (textBlocks.length >= 2 && totalEffChars >= 90) || totalEffChars >= 280;
      var isGate = !ok && detectVisibleAgeGate();
      return JSON.stringify({
        isNovelChapter: ok,
        title: title,
        bookTitle: bookTitle,
        paragraphCount: textBlocks.length,
        siteRuleId: rule ? rule.id : null,
        supportsInline: mountableCount >= 2,
        isAgeGate: isGate
      });
    },

    extract: function () {
      var rule = matchRule();
      var title = extractTitle(rule);
      var blocks = [];
      var author = extractAuthor(rule);
      var bookTitle = extractBookTitle(rule, title);

      if (rule && rule.metaContent) {
        var px = extractPixivMeta();
        if (px) {
          title = px.title || title;
          author = px.author || author;
          bookTitle = px.bookTitle || bookTitle || title;
          blocks = px.blocks;
        }
      }

      if (!blocks.length) {
        blocks = extractBestBlocks(rule, false).blocks;
      }

      var textBlocks = blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; });
      var isGate = textBlocks.length < 2 && detectVisibleAgeGate();

      var choices = [];
      if (rule && rule.choiceSelector) {
        try {
          document.querySelectorAll(rule.choiceSelector).forEach(function (a) {
            var t = norm(a.textContent || '');
            if (t && a.href && choices.length < 12) choices.push({ text: t, url: a.href });
          });
        } catch (e) {}
      }

      var chapterList = [];
      var sel = document.querySelector('#selected_id, select#chap_select, select[name="chapter"], select[class*="chapter" i]');
      if (sel && sel.options && sel.options.length >= 2) {
        for (var i = 0; i < sel.options.length; i++) {
          var opt = sel.options[i];
          var val = (opt.value || '').trim();
          if (!val) continue;
          var url = null;
          if (/^https?:\/\//i.test(val) || val.startsWith('/')) {
            try { url = new URL(val, location.href).href; } catch (e) {}
          } else if (/^\d+$/.test(val)) {
            if (/archiveofourown\.org$/i.test(location.hostname)) {
              var m1 = location.pathname.match(/^(\/works\/\d+)/);
              if (m1) url = location.origin + m1[1] + '/chapters/' + val;
            } else if (/fanfiction\.net$/i.test(location.hostname)) {
              var m2 = location.pathname.match(/^(\/s\/\d+\/)\d+(\/.*)?$/);
              if (m2) url = location.origin + m2[1] + val + (m2[2] || '');
            }
          }
          if (url) chapterList.push({ url: url, title: norm(opt.textContent || '') || ('Chapter ' + (i + 1)) });
        }
      }

      return JSON.stringify({
        url: location.href,
        hostname: location.hostname,
        siteRuleId: rule ? rule.id : null,
        title: title,
        bookTitle: bookTitle || title,
        author: author || location.hostname,
        isAgeGate: isGate,
        blocks: blocks,
        choices: choices,
        prevUrl: findLink(rule, 'prev'),
        nextUrl: findLink(rule, 'next'),
        intraNextUrl: findNextIntraPage(rule),
        chapterList: chapterList
      });
    },

    _inlineSessionId: 0,

    prepareInline: function (sessionId) {
      this.clearInline();
      this._inlineSessionId = Number(sessionId) || 1;
      var rule = matchRule();
      var extracted = extractBestBlocks(rule, true);
      var container = extracted.container;
      var blocks = extracted.blocks;
      var hostEls = extracted.hostEls || [];
      if (!container || !blocks.length) {
        return JSON.stringify({
          sessionId: this._inlineSessionId,
          firstVisibleIndex: 0,
          items: []
        });
      }
      ensureInlineStyle(container);
      _inlineContainer = container;
      _inlineRule = rule;
      _inlineUseLeafDivs = !!extracted.usedLeafDivs;
      _inlineNodes = Object.create(null);
      _inlineBoxes = Object.create(null);

      var out = [];
      var maxIdx = -1;
      var firstVisibleIdx = -1;
      for (var i = 0; i < blocks.length; i++) {
        if (blocks[i].type === 'TEXT' && blocks[i].kind !== 'DIVIDER') {
          var host = hostEls[i] || container.querySelector('[data-yiyue-idx="' + i + '"]');
          if (host) {
            _inlineNodes[i] = host;
            if (i > maxIdx) maxIdx = i;
            out.push({ index: i, text: blocks[i].text, kind: blocks[i].kind });
            if (firstVisibleIdx === -1) {
              try {
                if (host.getBoundingClientRect().bottom > 20) firstVisibleIdx = i;
              } catch (e) {}
            }
          }
        }
      }
      _inlineNextIdx = maxIdx + 1;
      if (firstVisibleIdx === -1) {
        firstVisibleIdx = out.length > 0 ? out[0].index : 0;
      }
      return JSON.stringify({
        sessionId: this._inlineSessionId,
        firstVisibleIndex: firstVisibleIdx,
        items: out
      });
    },

    applyInlineBatch: function (sessionId, itemsJson) {
      var sid = Number(sessionId);
      if (!this._inlineSessionId || sid !== this._inlineSessionId) return 0;
      var items;
      try {
        items = typeof itemsJson === 'string' ? JSON.parse(itemsJson) : itemsJson;
      } catch (e) {
        return 0;
      }
      if (!Array.isArray(items) || !items.length) return 0;
      var self = this;
      var run = function () {
        if (sid !== self._inlineSessionId) return;
        for (var i = 0; i < items.length; i++) {
          var it = items[i];
          if (!it) continue;
          var idx = it.idx !== undefined && it.idx !== null ? it.idx : it.index;
          if (idx === undefined || idx === null) continue;
          var host = _inlineNodes[idx];
          if (!host || !host.isConnected) {
            host = (_inlineContainer && _inlineContainer.querySelector('[data-yiyue-idx="' + idx + '"]')) ||
              document.querySelector('[data-yiyue-idx="' + idx + '"]');
            if (host) _inlineNodes[idx] = host;
          }
          if (host) {
            upsertInlineBox(host, idx, String(it.text || ''), !!it.isPreview, !!it.viaBackup);
          }
        }
      };
      if (typeof window.requestAnimationFrame === 'function') {
        window.requestAnimationFrame(run);
      } else {
        run();
      }
      return items.length;
    },

    setInline: function (sessionId, idx, text, isPreview, viaBackup) {
      if (!this._inlineSessionId || Number(sessionId) !== this._inlineSessionId) return;
      var host = _inlineNodes[idx];
      if (!host || !host.isConnected) {
        host = (_inlineContainer && _inlineContainer.querySelector('[data-yiyue-idx="' + idx + '"]')) ||
          document.querySelector('[data-yiyue-idx="' + idx + '"]');
        if (host) _inlineNodes[idx] = host;
      }
      if (!host) return;
      upsertInlineBox(host, idx, String(text || ''), !!isPreview, !!viaBackup);
    },

    scanNewInlineItems: function (sessionId) {
      if (!this._inlineSessionId || Number(sessionId) !== this._inlineSessionId || !_inlineContainer || !_inlineContainer.isConnected) {
        return '[]';
      }
      var strict = !!(_inlineRule && _inlineRule.strictVisibility);
      var added = [];
      var sel = 'p, center, blockquote, pre, li, h1, h2, h3, h4, h5, h6';
      var els = Array.prototype.slice.call(_inlineContainer.querySelectorAll(sel));

      var collectFrom = function (list, isLeafDivMode) {
        for (var i = 0; i < list.length; i++) {
          var el = list[i];
          if (!el || el === _inlineContainer) continue;
          if (el.hasAttribute('data-yiyue-idx')) continue;
          if (el.classList && el.classList.contains('yiyue-inline-trans')) continue;
          if (el.closest('.yiyue-inline-trans')) continue;
          if (el.querySelector('.yiyue-inline-trans, [data-yiyue-idx], .yiyue-br-wrap, .yiyue-br-seg')) continue;
          if (isSiteChrome(el, _inlineContainer) || !isVisible(el, strict)) continue;
          try {
            if (isLeafDivMode) {
              if (el.querySelector('div, p, section, article, blockquote, pre, ul, ol, table')) continue;
            } else {
              if (el.querySelector('p, blockquote, pre, h1, h2, h3, h4, h5, h6')) continue;
            }
          } catch (e) {}
          var text = cleanTextWithoutRuby(el);
          if (!text || SCENE_BREAK_RE.test(text)) continue;
          var tag = el.tagName.toUpperCase();
          var kind = /^H[1-6]|CENTER$/.test(tag) ? 'HEADING' : 'BODY';
          var idx = _inlineNextIdx++;
          el.setAttribute('data-yiyue-idx', String(idx));
          _inlineNodes[idx] = el;
          added.push({ index: idx, text: text, kind: kind });
        }
      };

      collectFrom(els, false);
      if (added.length === 0 && _inlineUseLeafDivs) {
        collectFrom(Array.prototype.slice.call(_inlineContainer.querySelectorAll('div')), true);
      }
      return JSON.stringify(added);
    },

    clearInline: function () {
      this._inlineSessionId = 0;
      clearContainerInlineMarks(document);
      if (_inlineContainer && _inlineContainer.ownerDocument !== document) {
        clearContainerInlineMarks(_inlineContainer);
      } else if (_inlineContainer) {
        try {
          var rn = typeof _inlineContainer.getRootNode === 'function' ? _inlineContainer.getRootNode() : null;
          if (rn && rn !== document) clearContainerInlineMarks(rn);
        } catch (e) {}
      }
      _inlineNodes = Object.create(null);
      _inlineBoxes = Object.create(null);
      _inlineNextIdx = 0;
      _inlineContainer = null;
      _inlineRule = null;
      _inlineUseLeafDivs = false;
    },

    sandboxTestRule: function (candidateRuleJson) {
      var measureCurrent = function () {
        var rule = matchRule();
        var blocks = [];
        if (rule && rule.metaContent) {
          var px = extractPixivMeta();
          if (px && px.blocks && px.blocks.length) blocks = px.blocks;
        }
        if (!blocks.length) {
          blocks = extractBestBlocks(rule, false).blocks;
        }
        var textBlocks = blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; });
        var effChars = 0;
        for (var i = 0; i < textBlocks.length; i++) {
          effChars += effectiveTextLength(textBlocks[i].text);
        }
        var isGate = textBlocks.length < 2 && detectVisibleAgeGate();
        return { paragraphs: textBlocks.length, effChars: Math.round(effChars), isAgeGate: isGate };
      };

      var oldStat = measureCurrent();
      var savedCustom = customRule;
      var newStat;
      try {
        var parsed = candidateRuleJson
          ? (typeof candidateRuleJson === 'string' ? JSON.parse(candidateRuleJson) : candidateRuleJson)
          : null;
        customRule = sanitizeCustomRule(parsed);
        newStat = measureCurrent();
      } catch (e) {
        newStat = { paragraphs: 0, effChars: 0, isAgeGate: false };
      } finally {
        customRule = savedCustom;
      }

      return JSON.stringify({
        oldParagraphs: oldStat.paragraphs,
        oldEffChars: oldStat.effChars,
        newParagraphs: newStat.paragraphs,
        newEffChars: newStat.effChars,
        isAgeGate: newStat.isAgeGate
      });
    },

    collectDomHints: function () {
      var rule = matchRule();
      var title = extractTitle(rule);
      var els = document.querySelectorAll('article, main, section, [id*="content" i], [class*="content" i], [id*="chapter" i], [class*="chapter" i], [id*="story" i], [class*="story" i], .prose, #story, pre');
      var hints = [];
      for (var i = 0; i < els.length && hints.length < 15; i++) {
        var el = els[i];
        if (!isVisible(el, false)) continue;
        var txt = norm(el.textContent || '');
        if (txt.length < 40) continue;
        hints.push({
          selector: describeEl(el),
          textLen: txt.length,
          pCount: el.querySelectorAll('p').length,
          brCount: el.querySelectorAll('br').length,
          sample: txt.slice(0, 90)
        });
      }
      var headings = [];
      document.querySelectorAll('h1, h2, h3, .title, [class*="title" i]').forEach(function (h) {
        if (headings.length >= 10 || !isVisible(h, false)) return;
        var t = norm(h.textContent || '');
        if (t && t.length <= 120 && !AGE_GATE_RE.test(t)) {
          headings.push({ selector: describeEl(h), text: t });
        }
      });
      var navLinks = [];
      document.querySelectorAll('a[href]').forEach(function (a) {
        if (navLinks.length >= 16 || !isVisible(a, false)) return;
        var t = norm(a.textContent || '');
        var rel = a.getAttribute('rel') || '';
        if (rel || /next|prev|chapter|story|index|contents|下一|上一|目录|次へ|前へ/i.test(t + ' ' + (a.className || ''))) {
          navLinks.push({
            selector: describeEl(a),
            text: t.slice(0, 60),
            rel: rel,
            href: a.getAttribute('href') || ''
          });
        }
      });
      return JSON.stringify({
        hostname: location.hostname,
        url: location.href,
        documentTitle: document.title || '',
        currentTitle: title,
        hints: hints,
        headings: headings,
        navLinks: navLinks
      });
    }
  };
})();
