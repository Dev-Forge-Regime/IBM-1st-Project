import createDOMPurify from 'dompurify';

// Match the rich editor's controls. Never copy arbitrary CSS, even on spans.
const color =
  /^(?:#[a-f\d]{3}|#[a-f\d]{6}|rgb\(\s*\d{1,3}\s*,\s*\d{1,3}\s*,\s*\d{1,3}\s*\))$/i;
const alignment = /^(?:left|center|right)$/i;
const styles = new Map([
  ['color', color],
  ['font-size', /^(?:12|14|16|18|20|24|28|32)px$/],
  ['font-weight', /^(?:bold|700)$/],
  ['font-style', /^italic$/],
  ['text-decoration', /^underline$/],
  ['text-align', alignment],
]);

function filterStyle(raw) {
  const safe = [];
  for (const part of raw.split(';')) {
    const separator = part.indexOf(':');
    if (separator < 0) continue;
    const name = part.slice(0, separator).trim().toLowerCase();
    const value = part.slice(separator + 1).trim();
    if (styles.get(name)?.test(value)) safe.push(`${name}: ${value}`);
  }
  return safe.join('; ');
}

function localViewUrl(src) {
  const match = /^(?:\/api)?\/files\/([1-9]\d*)\/view$/.exec(src);
  return match ? `/api/files/${match[1]}/view` : null;
}

export function boardFileUrl(file, action = 'view') {
  if (Number.isSafeInteger(file?.fileId) && file.fileId > 0)
    return `/api/files/${file.fileId}/${action}`;
  return action === 'view' ? localViewUrl(file?.viewUrl) : null;
}

const purifier = createDOMPurify(window);
purifier.addHook('uponSanitizeAttribute', (node, attr) => {
  switch (attr.attrName) {
    case 'src':
      attr.keepAttr =
        node.localName === 'img' && !!localViewUrl(attr.attrValue);
      break;
    case 'href':
      attr.keepAttr =
        node.localName === 'a' &&
        /^(?:https?:\/\/|\/(?![\\/])|#)/i.test(attr.attrValue);
      break;
    case 'style':
      attr.attrValue = filterStyle(attr.attrValue);
      attr.keepAttr = !!attr.attrValue;
      break;
    case 'color':
      attr.keepAttr = color.test(attr.attrValue);
      break;
    case 'align':
      attr.keepAttr = alignment.test(attr.attrValue);
      break;
  }
});
purifier.addHook('afterSanitizeAttributes', (node) => {
  if (node.localName === 'a') node.setAttribute('rel', 'noreferrer noopener');
});

export function sanitizeBoardHtml(html, files, pendingImages) {
  if (!html || typeof html !== 'string' || !purifier.isSupported) return '';
  // Parse in an inert template so a tracker cannot load before sanitization.
  const template = document.createElement('template');
  template.innerHTML = html;
  const uploaded = new Map();
  if (Array.isArray(files)) {
    files.forEach((file, index) => {
      const url = boardFileUrl(file);
      if (file.viewUrl) uploaded.set(file.viewUrl, url);
      const blob = pendingImages?.[index]?.blobUrl;
      if (blob) uploaded.set(blob, url);
    });
  }
  for (const image of template.content.querySelectorAll('img')) {
    const source = image.getAttribute('src');
    const url = uploaded.get(source) ?? localViewUrl(source);
    if (url) image.setAttribute('src', url);
    else image.remove();
  }
  return purifier.sanitize(template.content, {
    ALLOWED_TAGS: [
      'p',
      'br',
      'div',
      'span',
      'b',
      'strong',
      'em',
      'i',
      'u',
      'font',
      'ol',
      'ul',
      'li',
      'blockquote',
      'pre',
      'code',
      'a',
      'img',
    ],
    ALLOWED_ATTR: ['style', 'color', 'align', 'src', 'alt', 'href', 'title'],
    ALLOW_DATA_ATTR: false,
    ALLOW_ARIA_ATTR: false,
  });
}
