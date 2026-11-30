(function () {
  'use strict';
  if (window.__YiYue && window.__YiYue.__version === '1.3') return;

  var RULES = [
    {
      id: 'mcstories',
      match: /(^|\.)mcstories\.com$/i,
      bookTitleSelector: 'h3.title, h2.title, .mc_title, article > h1, h1',
      titleSelector: 'h3.title, h2.title, .mc_title, article > h1, h2, h1, .title',
      contentSelector: '#mcstories, article, div.story',
      bodyParagraphs: true,
      metaFilter: true,
      guessNextChapter: true
    },
    {
      id: 'literotica',
      match: /(^|\.)literotica\.com$/i,
      bookTitleSelector: 'h1[class*="_title"], h1.headline, .b-story-header h1, .j_bm h1',
      titleSelector: 'h1[class*="_title"], h1.headline, .b-story-header h1, .j_bm h1',
      contentSelector: '.aa_ht > div, .aa_ht, .b-story-body-x > div, .b-story-body-x, [class*="_article__content"], .panel.article',
      nextPageSelector: 'a[class*="_pagination__item"][title*="Next" i], a.l_bJ[title*="Next" i], .b-pager-next a[href*="?page="], a[rel="next"][href*="?page="]',
      nextChapterSelector: '[class*="_series__next"] a[href*="/s/"], [class*="_ReadNext"] a[href*="/s/"], .b-pager-next a:not([href*="?page="])',
      prevChapterSelector: '[class*="_series__prev"] a[href*="/s/"], .b-pager-prev a:not([href*="?page="])'
    },
    {
      id: 'readonlymind',
      match: /(^|\.)readonlymind\.com$/i,
      bookTitleSelector: '.chapter-overview > header h1, .story-overview h1, meta[property="og:title"]',
      titleSelector: '.chapter-overview > header h2, .chapter-title, .chapter-overview > header h1',
      authorSelector: 'meta[name="author"], .chapter-overview > header h3 a, .chapter-overview a.author, .story-overview a.author',
      contentSelector: 'section#chapter-content, #chapter-content, .chapter-prose, .chapter-content',
      nextChapterSelector: '.chapter-navigation-next a, nav.chapter-navigation a[rel="next"]',
      prevChapterSelector: '.chapter-navigation-previous a, nav.chapter-navigation a[rel="prev"]',
      guessNextChapter: true
    },
    {
      id: 'ao3',
      match: /(^|\.)archiveofourown\.org$/i,
      bookTitleSelector: 'h2.title.heading, .preface h2.title',
      titleSelector: '#chapters > .chapter h3.title, h2.title.heading',
      authorSelector: '.preface a[rel="author"], h3.byline a[rel="author"]',
      contentSelector: '#chapters > .chapter > div.userstuff[role="article"], #chapters div.userstuff[role="article"], #workskin div.userstuff',
      nextChapterSelector: 'li.chapter.next a',
      prevChapterSelector: 'li.chapter.previous a'
    },
    {
      id: 'royalroad',
      match: /(^|\.)royalroad\.com$/i,
      bookTitleSelector: '.fic-header h2, .fic-header h1, .fic-title h1',
      titleSelector: '.fic-header h1, h1.font-white',
      authorSelector: '.fic-header h4 a, .fic-header a[href*="/profile/"]',
      contentSelector: '.chapter-inner.chapter-content',
      nextChapterSelector: '.nav-buttons a[rel="next"]',
      prevChapterSelector: '.nav-buttons a[rel="prev"]',
      strictVisibility: true
    },
    {
      id: 'scribblehub',
      match: /(^|\.)scribblehub\.com$/i,
      bookTitleSelector: '.chp_byauthor a[href*="/series/"], .fic_title',
      titleSelector: '.chapter-title',
      authorSelector: '.chp_byauthor a[href*="/profile/"], .auth_name_fic',
      contentSelector: '#chp_raw',
      nextChapterSelector: 'a.btn-next',
      prevChapterSelector: 'a.btn-prev'
    },
    {
      id: 'fanfiction',
      match: /(^|\.)fanfiction\.net$/i,
      bookTitleSelector: '#profile_top b.xcontrast_txt',
      titleSelector: '#profile_top b.xcontrast_txt',
      authorSelector: '#profile_top a.xcontrast_txt[href*="/u/"]',
      contentSelector: '#storytext'
    },
    {
      id: 'chyoa',
      match: /(^|\.)chyoa\.com$/i,
      bookTitleSelector: '.story-head h1, header.question-header h1',
      titleSelector: 'header.question-header h1, .story-head h1',
      contentSelector: '.chapter-content',
      choiceSelector: '.question-content ul li a[href]'
    },
    {
      id: 'syosetu',
      match: /(^|\.)syosetu\.com$/i,
      bookTitleSelector: '.p-novel__title, .novel_title, .c-announce a[href*="/"]',
      titleSelector: '.p-novel__subtitle, .novel_subtitle, .p-novel__title',
      authorSelector: '.p-novel__author a, .novel_writername a',
      contentSelector: '.js-novel-text.p-novel__text--honbun, .p-novel__body, #novel_honbun',
      nextChapterSelector: '.c-pager__item--next, a.novelview_pager-next',
      prevChapterSelector: '.c-pager__item--before, a.novelview_pager-before'
    },
    {
      id: 'kakuyomu',
      match: /(^|\.)kakuyomu\.jp$/i,
      bookTitleSelector: '#contentMain-header-workTitle, .widget-workTitle',
      titleSelector: '.widget-episodeTitle',
      authorSelector: '#contentMain-header-author a',
      contentSelector: '.widget-episodeBody',
      nextChapterSelector: '#contentMain-readNextEpisode, a[href*="/episodes/"][rel="next"]',
      prevChapterSelector: '#contentMain-readPreviousEpisode, a[href*="/episodes/"][rel="prev"]'
    },
    {
      id: 'nifty',
      match: /(^|\.)nifty\.org$/i,
      titleSelector: 'h1, h2, title',
      unwrapPre: true,
      metaFilter: true
    },
    {
      id: 'wattpad',
      match: /(^|\.)wattpad\.com$/i,
      titleSelector: 'header h1, h2.part-title',
      contentSelector: 'pre > p, .panel-reading pre, [data-page-number]',
      nextChapterSelector: 'a.next-part-link'
    },
    {
      id: 'pixiv',
      match: /(^|\.)pixiv\.net$/i,
      titleSelector: 'h1, .title, [class*="title"]',
      metaContent: true
    }
  ];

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

  var customRule = null;

  function norm(s) {
    return String(s || '')
      .replace(/\u00a0/g, ' ')
      .replace(/[\u200b-\u200d\ufeff]/g, '')
      .replace(/\r/g, '')
      .replace(/[ \t]+\n/g, '\n')
      .trim();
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
      var p = (u.pathname || '/').replace(/%40/g, '@').replace(/\/+$/, '') || '/';
      var m = p.match(/^(\/@[^/]+\/[^/]+)(?:\/\d+.*)?$/) ||
        p.match(/^(\/works\/\d+)(?:\/(?:chapters|episodes)\/\d+)?$/i) ||
        p.match(/^(\/fiction\/\d+)(?:\/[^/]+)?(?:\/chapter\/\d+(?:\/[^/]+)?)?$/i) ||
        p.match(/^(\/s\/\d+)(?:\/\d+(?:\/.*)?)?$/i) ||
        p.match(/^(.+?)\/(?:ch(?:ap(?:ter)?)?[-_]?)?\d+(?:[-_]\d+)?(?:\.html?)?$/i);
      return u.origin + (m ? m[1] : p);
    } catch (e) { return ''; }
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
      if (RULES[i].match.test(host)) { base = RULES[i]; break; }
    }
    if (!customRule) return base;
    return Object.assign({}, base || {}, customRule);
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
    if (el.closest(OVERLAY_ANCESTOR_SEL)) return false;
    var modalAncestor = el.closest('[id*="modal" i], [class*="modal" i], [class*="popup" i], [role="dialog"]');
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
      var cs = getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden') return false;
      if (strict) {
        if (parseFloat(cs.opacity) === 0 || parseFloat(cs.fontSize) === 0 || cs.clipPath === 'inset(100%)') return false;
      }
      return true;
    } catch (e) { return true; }
  }

  function cleanTextWithoutRuby(el) {
    if (!el) return '';
    if (el.tagName && el.tagName.toUpperCase() === 'META') {
      return norm(el.getAttribute('content') || '');
    }
    var clone = el.cloneNode(true);
    clone.querySelectorAll('rt, rp, script, style, noscript, button, select').forEach(function (n) { n.remove(); });
    clone.querySelectorAll('br').forEach(function (br) { br.replaceWith('\n'); });
    return norm(clone.textContent || '');
  }

  function queryVisibleByPriority(selectorGroup, skipSiteNavbar) {
    if (!selectorGroup) return null;
    var siteBrand = skipSiteNavbar ? detectSiteBrand() : '';
    var parts = String(selectorGroup).split(',').map(function (s) { return s.trim(); }).filter(Boolean);
    for (var i = 0; i < parts.length; i++) {
      try {
        var list = document.querySelectorAll(parts[i]);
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

  function scoreEl(el) {
    var raw = el.textContent || '';
    if (raw.length < 240) return 0;
    var text = norm(raw);
    if (text.length < 220) return 0;
    var links = el.getElementsByTagName('a');
    var linkLen = 0;
    for (var i = 0; i < links.length; i++) linkLen += (links[i].textContent || '').trim().length;
    var linkRatio = Math.min(1, linkLen / text.length);
    if (linkRatio > 0.55) return 0;
    var pCount = el.getElementsByTagName('p').length;
    var brCount = el.getElementsByTagName('br').length;
    var punct = (text.match(/[，。！？；：“”‘’,.!?;:"'—…]/g) || []).length;
    var punctBonus = Math.min(1.25, 0.65 + (punct / Math.max(1, text.length)) * 12);
    var paraBonus = Math.min(1.3, 0.55 + Math.min(20, pCount + Math.floor(brCount / 2)) * 0.045);
    var tag = el.tagName.toUpperCase();
    var ident = tag + ' ' + (typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '');
    var boost = (tag === 'ARTICLE' || /chapter|story|novel|episode|entry-content|post-content|honbun|userstuff|aa_ht/i.test(ident)) ? 1.28 : (tag === 'MAIN' ? 1.1 : 1);
    return text.length * (1 - linkRatio) * punctBonus * paraBonus * boost;
  }

  function findContentContainer(rule) {
    if (rule && rule.contentSelector) {
      var explicit = queryVisibleByPriority(rule.contentSelector, false);
      if (explicit && norm(explicit.textContent).length >= 80) return explicit;
    }
    var candidates = new Set();
    try {
      document.querySelectorAll(HINTS.join(',')).forEach(function (el) { candidates.add(el); });
      var ps = document.querySelectorAll('p, blockquote, pre');
      for (var i = 0; i < Math.min(ps.length, 240); i += Math.max(1, Math.ceil(ps.length / 60))) {
        var parent = ps[i].parentElement;
        if (parent && parent !== document.body && parent !== document.documentElement) candidates.add(parent);
      }
    } catch (e) {}
    var best = null;
    var bestScore = 0;
    candidates.forEach(function (el) {
      if (isSiteChrome(el) || !isVisible(el, false)) return;
      var s = scoreEl(el);
      if (s > bestScore) { bestScore = s; best = el; }
    });
    return best || document.body;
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

  function findLink(rule, dir) {
    var curClean = cleanUrlForCompare(location.href);
    var isValidCand = function (rawHref) {
      if (!rawHref || /^(?:javascript:|mailto:|tel:|#)/i.test(String(rawHref).trim())) return null;
      try {
        var u = new URL(rawHref, location.href);
        if (!/^https?:$/i.test(u.protocol)) return null;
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
      if (relHit) return relHit;
    }

    var re = dir === 'next' ? NEXT_TEXT_RE : PREV_TEXT_RE;
    var links = document.querySelectorAll('a[href]');
    for (var i = 0; i < links.length; i++) {
      var txt = norm(links[i].textContent || '').replace(/\s+/g, ' ');
      if (re.test(txt)) {
        var txtHit = isValidCand(links[i].getAttribute('href') || links[i].href);
        if (txtHit) return txtHit;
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
          if (!cand) continue;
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

  function extractBlocksFromContainer(container, rule, attachInlineIds) {
    var strict = !!(rule && rule.strictVisibility);
    var blocks = [];

    var nodeSel = 'p, center, blockquote, pre, li, hr, img, h1, h2, h3, h4, h5, h6';
    var els = Array.prototype.slice.call(container.querySelectorAll(nodeSel));

    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (el.closest('.yiyue-inline-trans')) continue;
      if (isSiteChrome(el, container) || !isVisible(el, strict)) continue;
      var tag = el.tagName.toUpperCase();

      if (tag === 'IMG') {
        var src = el.currentSrc || el.getAttribute('src') || el.getAttribute('data-src') || '';
        if (!src || /^data:image\/svg/i.test(src)) continue;
        try { src = new URL(src, location.href).href; } catch (e) { continue; }
        var rect = el.getBoundingClientRect();
        if ((rect.width > 0 && rect.width < 60) || (rect.height > 0 && rect.height < 60)) continue;
        if (/avatar|emoji|icon|badge|logo|pixel|tracker/i.test(src + ' ' + (el.className || ''))) continue;
        blocks.push({ type: 'IMAGE', url: src, caption: norm(el.getAttribute('alt') || '') || null });
        continue;
      }

      if (tag === 'HR') {
        blocks.push({ type: 'TEXT', text: '✦  ✦  ✦', kind: 'DIVIDER' });
        continue;
      }

      if (tag === 'PRE' && ((rule && rule.unwrapPre) || (el.textContent || '').length > 500)) {
        var preParas = unwrapPre(el.textContent || '');
        for (var j = 0; j < preParas.length; j++) {
          blocks.push({ type: 'TEXT', text: preParas[j], kind: SCENE_BREAK_RE.test(preParas[j]) ? 'DIVIDER' : 'BODY' });
        }
        continue;
      }

      try {
        if (el.querySelector('p, blockquote, pre, h1, h2, h3, h4, h5, h6')) continue;
      } catch (e) {}

      var text = cleanTextWithoutRuby(el);
      if (!text) continue;
      var kind = SCENE_BREAK_RE.test(text) ? 'DIVIDER' : (/^H[1-6]|CENTER$/.test(tag) ? 'HEADING' : 'BODY');
      if (attachInlineIds && kind !== 'DIVIDER') {
        el.setAttribute('data-yiyue-idx', String(blocks.length));
      }
      blocks.push({ type: 'TEXT', text: text, kind: kind, inlineReady: attachInlineIds });
    }

    // 兼容用叶子 <div> 作为段落的网站（同时支持原地直译挂载）
    if (blocks.filter(function (b) { return b.type === 'TEXT'; }).length < 2) {
      var divs = Array.prototype.slice.call(container.querySelectorAll('div'));
      for (var d = 0; d < divs.length; d++) {
        var divEl = divs[d];
        if (divEl === container || divEl.closest('.yiyue-inline-trans')) continue;
        if (isSiteChrome(divEl, container) || !isVisible(divEl, strict)) continue;
        if (divEl.querySelector('div, p, section, article, blockquote, pre, ul, ol, table')) continue;
        var dt = cleanTextWithoutRuby(divEl);
        if (!dt) continue;
        var dk = SCENE_BREAK_RE.test(dt) ? 'DIVIDER' : 'BODY';
        if (attachInlineIds && dk !== 'DIVIDER') {
          divEl.setAttribute('data-yiyue-idx', String(blocks.length));
        }
        blocks.push({ type: 'TEXT', text: dt, kind: dk, inlineReady: attachInlineIds });
      }
    }

    if (blocks.filter(function (b) { return b.type === 'TEXT'; }).length < 2) {
      var clone = container.cloneNode(true);
      clone.querySelectorAll('rt, rp, script, style, noscript, nav, aside, footer, form, button, select, ' + OVERLAY_ANCESTOR_SEL).forEach(function (n) { n.remove(); });
      clone.querySelectorAll('br').forEach(function (br) { br.replaceWith('\n'); });
      clone.querySelectorAll('hr').forEach(function (hr) { hr.replaceWith('\n\n✦  ✦  ✦\n\n'); });
      var rawText = (rule && rule.unwrapPre) ? unwrapPre(clone.textContent || '').join('\n\n') : (clone.textContent || '');
      var split = rawText.replace(/\r/g, '').split(/\n\s*\n/).map(norm).filter(Boolean);
      if (split.length < 2) split = rawText.replace(/\r/g, '').split('\n').map(norm).filter(Boolean);
      if (split.length >= 2) {
        blocks = split.map(function (p) {
          return { type: 'TEXT', text: p, kind: SCENE_BREAK_RE.test(p) ? 'DIVIDER' : 'BODY' };
        });
      }
    }
    return blocks;
  }

  function extractBestBlocks(rule, attachInlineIds) {
    var container = findContentContainer(rule);
    var blocks = container ? extractBlocksFromContainer(container, rule, attachInlineIds) : [];
    var textCount = blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; }).length;
    if (textCount < 2 && rule && rule.contentSelector) {
      var fallback = findContentContainer(null);
      if (fallback && fallback !== container) {
        var fbBlocks = extractBlocksFromContainer(fallback, rule, attachInlineIds);
        if (fbBlocks.length > blocks.length) {
          container = fallback;
          blocks = fbBlocks;
        }
      }
    }
    return { container: container, blocks: blocks };
  }

  function describeEl(el) {
    if (!el) return '';
    var cls = typeof el.className === 'string'
      ? el.className.trim().split(/\s+/).filter(Boolean).slice(0, 3).map(function (c) { return '.' + c; }).join('')
      : '';
    return el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + cls;
  }

  window.__YiYue = {
    __version: '1.3',

    setCustomRule: function (jsonStr) {
      try { customRule = jsonStr ? JSON.parse(jsonStr) : null; } catch (e) { customRule = null; }
    },

    analyze: function () {
      var rule = matchRule();
      if (rule && rule.metaContent) {
        var px = extractPixivMeta();
        if (px && px.blocks.length >= 1) {
          return JSON.stringify({
            isNovelChapter: true,
            title: px.title,
            bookTitle: px.bookTitle || px.title,
            paragraphCount: px.blocks.length,
            siteRuleId: rule.id,
            supportsInline: true,
            isAgeGate: false
          });
        }
      }
      var title = extractTitle(rule);
      var bookTitle = extractBookTitle(rule, title);
      var extracted = extractBestBlocks(rule, false);
      var textBlocks = extracted.blocks.filter(function (b) { return b.type === 'TEXT' && b.kind !== 'DIVIDER'; });
      var totalChars = textBlocks.reduce(function (s, b) { return s + b.text.length; }, 0);
      var ok = (textBlocks.length >= 2 && totalChars >= 90) || totalChars >= 280;
      var isGate = !ok && detectVisibleAgeGate();
      return JSON.stringify({
        isNovelChapter: ok,
        title: title,
        bookTitle: bookTitle,
        paragraphCount: textBlocks.length,
        siteRuleId: rule ? rule.id : null,
        supportsInline: textBlocks.length >= 2,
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
        chapterList: chapterList
      });
    },

    prepareInline: function () {
      this.clearInline();
      var rule = matchRule();
      var extracted = extractBestBlocks(rule, true);
      var container = extracted.container;
      var blocks = extracted.blocks;
      if (!container || !blocks.length) return '[]';
      var out = [];
      for (var i = 0; i < blocks.length; i++) {
        if (blocks[i].type === 'TEXT' && blocks[i].kind !== 'DIVIDER') {
          var host = container.querySelector('[data-yiyue-idx="' + i + '"]');
          if (host) {
            out.push({ index: i, text: blocks[i].text, kind: blocks[i].kind });
          }
        }
      }
      return JSON.stringify(out);
    },

    setInline: function (idx, text, isPreview, viaBackup) {
      var host = document.querySelector('[data-yiyue-idx="' + idx + '"]');
      if (!host) return;
      var sibling = host.nextElementSibling;
      var box = (sibling && sibling.classList && sibling.classList.contains('yiyue-inline-trans') && sibling.getAttribute('data-for') === String(idx))
        ? sibling
        : null;
      if (!box) {
        box = document.createElement('div');
        box.className = 'yiyue-inline-trans';
        box.setAttribute('data-for', String(idx));
        host.insertAdjacentElement('afterend', box);
      }
      var borderColor = viaBackup ? '#d97706' : '#b0563a';
      box.style.cssText = 'margin:6px 0 14px;padding:6px 12px;border-left:2.5px solid ' + borderColor + ';line-height:1.8;font-size:0.98em;opacity:' + (isPreview ? '0.75' : '1') + ';word-break:break-word;';
      box.textContent = text;
    },

    clearInline: function () {
      document.querySelectorAll('.yiyue-inline-trans').forEach(function (el) { el.remove(); });
      document.querySelectorAll('[data-yiyue-idx]').forEach(function (el) { el.removeAttribute('data-yiyue-idx'); });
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
