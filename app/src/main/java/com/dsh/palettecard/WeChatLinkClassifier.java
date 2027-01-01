package com.dsh.palettecard;

import java.io.IOException;

/** 抓取微信链接 HTML 并识别它是公众号文章还是图片贴，返回标题/账号供收藏记录使用。 */
public final class WeChatLinkClassifier {

    public static final class Result {
        public final WeChatHtmlParser.PageType type;
        public final String title;
        public final String account;

        Result(WeChatHtmlParser.PageType type, String title, String account) {
            this.type = type;
            this.title = title == null ? "" : title;
            this.account = account == null ? "" : account;
        }
    }

    private WeChatLinkClassifier() {
    }

    public static Result classify(String rawUrl) throws IOException {
        String url = WeChatUrl.normalize(rawUrl);
        if (url == null) {
            throw new IOException("链接格式不正确");
        }
        Result result = new Result(WeChatHtmlParser.PageType.UNKNOWN, "", "");
        for (int attempt = 0; attempt < 2; attempt++) {
            String html = WeChatArticleLoader.fetchHtml(url);
            WeChatHtmlParser.Parsed parsed = WeChatHtmlParser.parse(html);
            result = new Result(parsed.type, parsed.title, parsed.account);
            if (parsed.type != WeChatHtmlParser.PageType.UNKNOWN) {
                return result;
            }
            if (attempt == 0) {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return result;
    }
}
