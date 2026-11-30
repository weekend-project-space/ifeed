import { marked } from 'marked'
import DOMPurify from 'dompurify'

export function md2html(rawContent: string): string {
    const html = marked.parse(rawContent, { async: false });
    return DOMPurify.sanitize(html, { USE_PROFILES: { html: true } });
}
