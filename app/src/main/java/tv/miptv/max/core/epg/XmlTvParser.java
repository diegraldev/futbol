package tv.miptv.max.core.epg;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Small XMLTV reader: extracts only the programmes that overlap a time window.
 * Uses SimpleDateFormat instead of java.time for API 25 compatibility.
 */
public final class XmlTvParser {

    private XmlTvParser() {
    }

    public static final class Programme {
        public String channel;
        public String title;
        public String description;
        public String category;
        public long start;
        public long end;

        public Programme() {
        }
    }

    /**
     * Parse an XMLTV InputStream and return programmes overlapping
     * [fromMs, toMs] (inclusive of start, exclusive of end).
     */
    public static List<Programme> parseWindow(InputStream in, long fromMs, long toMs)
            throws XmlPullParserException, IOException {
        List<Programme> result = new ArrayList<>();
        if (in == null) {
            return result;
        }

        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(in, null);
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && "programme".equals(parser.getName())) {
                String channel = parser.getAttributeValue(null, "channel");
                String startRaw = parser.getAttributeValue(null, "start");
                String stopRaw = parser.getAttributeValue(null, "stop");

                Programme p = new Programme();
                p.channel = channel;
                p.start = parseXmltvTime(startRaw);
                p.end = parseXmltvTime(stopRaw);

                int inner = parser.next();
                while (inner != XmlPullParser.END_DOCUMENT
                        && !(inner == XmlPullParser.END_TAG
                             && "programme".equals(parser.getName()))) {
                    if (inner == XmlPullParser.START_TAG) {
                        String tag = parser.getName();
                        String text = parser.nextText();
                        if ("title".equals(tag)) p.title = text;
                        else if ("desc".equals(tag)) p.description = text;
                        else if ("category".equals(tag)) p.category = text;
                    }
                    inner = parser.next();
                }
                event = inner;

                if (p.start < toMs && p.end > fromMs) {
                    result.add(p);
                }
            }
            event = parser.next();
        }
        return result;
    }

    /** XMLTV times look like 20261130200000 +0100. */
    public static long parseXmltvTime(String value) {
        if (value == null || value.length() < 14) {
            return 0L;
        }
        String datePart = value.substring(0, 14);
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        try {
            long utc = format.parse(datePart).getTime();
            String tz = value.substring(14).trim();
            if (tz.matches("[+-]\\d{4}")) {
                int sign = tz.charAt(0) == '-' ? -1 : 1;
                int hours = Integer.parseInt(tz.substring(1, 3));
                int minutes = Integer.parseInt(tz.substring(3, 5));
                utc -= sign * (hours * 60 + minutes) * 60 * 1000L;
            }
            return utc;
        } catch (ParseException e) {
            return 0L;
        }
    }
}
