import type { Metadata, Viewport } from "next";
import type { ReactNode } from "react";
import { ServiceWorker } from "@/components/ServiceWorker";
import "./globals.css";

export const metadata: Metadata = {
  title: {
    default: "Mi Fútbol TV — fútbol en vivo",
    template: "%s · Mi Fútbol TV",
  },
  description:
    "Agenda de fútbol con hora de Ecuador, escudos reales y reproducción en el navegador. Premier League, LaLiga, Champions, Libertadores, LigaPro y más.",
  applicationName: "Mi Fútbol TV",
  keywords: ["fútbol en vivo", "agenda de fútbol", "Champions League", "LaLiga", "LigaPro", "Ecuador"],
  openGraph: {
    title: "Mi Fútbol TV — fútbol en vivo",
    description: "Todos los partidos del día, en hora de Ecuador, y el directo en tu navegador.",
    siteName: "Mi Fútbol TV",
    locale: "es_EC",
    type: "website",
  },
  twitter: { card: "summary_large_image", title: "Mi Fútbol TV", description: "Fútbol en vivo, sin instalar nada." },
  icons: {
    icon: [{ url: "/icon.svg", type: "image/svg+xml" }, { url: "/icon-192.png", sizes: "192x192", type: "image/png" }],
    apple: "/icon-192.png",
  },
};

export const viewport: Viewport = {
  themeColor: "#070B14",
  width: "device-width",
  initialScale: 1,
  viewportFit: "cover",
  colorScheme: "dark",
};

export default function RootLayout({ children }: Readonly<{ children: ReactNode }>) {
  return (
    <html lang="es">
      <head>
        <link rel="preconnect" href="https://fonts.googleapis.com" />
        <link rel="preconnect" href="https://fonts.gstatic.com" crossOrigin="anonymous" />
        <link
          href="https://fonts.googleapis.com/css2?family=Barlow+Condensed:wght@500;600;700;800&family=Inter:wght@400;500;600;700&display=swap"
          rel="stylesheet"
        />
      </head>
      <body>
        {children}
        <ServiceWorker />
      </body>
    </html>
  );
}
