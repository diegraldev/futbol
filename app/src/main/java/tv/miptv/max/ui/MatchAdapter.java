package tv.miptv.max.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import tv.miptv.max.R;
import tv.miptv.max.core.model.Match;
import tv.miptv.max.core.scraper.AgendaScraper;

/**
 * Grid de partidos para TV (3 columnas). Cada card es focusable con el D-pad y
 * se agranda suavemente (1.04x, 120 ms) al recibir foco: la navegación con el
 * control remoto del Fire TV se siente inmediata y "premium".
 *
 * <p>Sin asignaciones en el camino caliente: {@link CrestCache} ya no se vacía
 * (4 MB reales), {@link CrestDrawable} cachea sus emblemas y los listeners de
 * foco se crean una sola vez por ViewHolder.
 */
public class MatchAdapter extends RecyclerView.Adapter<MatchAdapter.ViewHolder> {

    public interface OnMatchClickListener {
        void onMatchClick(Match match);
    }

    private static final float FOCUS_SCALE = 1.04f;
    private static final long FOCUS_DURATION_MS = 120L;
    private static final float FOCUS_ELEVATION_DP = 6f;

    private static final int COLOR_LIVE = 0xFFFF3B5C;
    private static final int COLOR_UPCOMING = 0xFF00E5FF;
    private static final int COLOR_FINAL = 0xFF64748B;

    private final List<Match> matches = new ArrayList<>();
    private final OnMatchClickListener listener;
    private CrestCache crestCache;

    public MatchAdapter(OnMatchClickListener listener) {
        this(null, listener);
    }

    public MatchAdapter(CrestCache crestCache, OnMatchClickListener listener) {
        this.crestCache = crestCache;
        this.listener = listener;
    }

    public void submitList(List<Match> items) {
        matches.clear();
        if (items != null) {
            matches.addAll(items);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_match, parent, false);
        view.setFocusable(true);
        view.setClickable(true);
        return new ViewHolder(view, listener);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        final Match match = matches.get(position);
        final Context ctx = holder.itemView.getContext();

        // Escala: si la vista se recicla mientras tenía foco, no dejes el zoom pegado.
        if (!holder.itemView.hasFocus()) {
            holder.itemView.setScaleX(1f);
            holder.itemView.setScaleY(1f);
            holder.itemView.setElevation(0f);
        }

        holder.local.setText(match.getLocal());
        holder.visitante.setText(match.getVisitante());

        // ---- Cabecera: emblema de la competición + nombre de liga ----
        holder.ligaIcon.setImageResource(leagueIconRes(match.getLiga()));
        holder.liga.setText(leagueLabel(match));

        // ---- Cabecera: estado / hora (badge a la derecha) ----
        EcuTime.Info info = EcuTime.clasificar(match.getKickoffIso(), System.currentTimeMillis());
        if (info.estado == EcuTime.Estado.EN_VIVO) {
            holder.hora.setText(ctx.getString(R.string.badge_live_minute, info.minuto));
            holder.hora.setTextColor(COLOR_LIVE);
            holder.hora.setBackgroundResource(R.drawable.badge_live);
        } else if (info.estado == EcuTime.Estado.PROXIMO) {
            String hora = match.getHora() == null ? "" : match.getHora().trim();
            if (hora.isEmpty()) {
                hora = EcuTime.horaEcu(info.startMs);
            }
            holder.hora.setText(ctx.getString(R.string.badge_time_ecu, hora));
            holder.hora.setTextColor(COLOR_UPCOMING);
            holder.hora.setBackgroundResource(R.drawable.badge_upcoming);
        } else {
            holder.hora.setText(R.string.badge_final);
            holder.hora.setTextColor(COLOR_FINAL);
            holder.hora.setBackgroundResource(R.drawable.badge_upcoming);
        }

        // ---- Pie: fuentes / canales ----
        holder.sources.setText(describeSources(ctx, match));

        // ---- Escudos: pack real primero; si no hay, emblema procedural ----
        setCrest(holder.escudoLocal, match.getLocal());
        setCrest(holder.escudoVisitante, match.getVisitante());

        holder.match = match;
    }

    @Override
    public int getItemCount() {
        return matches.size();
    }

    private void setCrest(ImageView view, String team) {
        if (crestCache == null) {
            crestCache = new CrestCache(view.getContext());
        }
        Bitmap real = crestCache.get(team);
        if (real != null) {
            view.setImageBitmap(real);
        } else {
            view.setImageDrawable(CrestDrawable.create(view.getResources(), team));
        }
    }

    /**
     * Emblema vectorial de la competición (14 dp en la cabecera de la card).
     * Se resuelve con la misma categoría que los chips de filtro.
     */
    static int leagueIconRes(String liga) {
        switch (AgendaScraper.normalizeLeagueCategory(liga)) {
            case "CHAMPIONS":
                return R.drawable.ic_league_champions;
            case "PREMIER":
                return R.drawable.ic_league_premier;
            case "LALIGA":
                return R.drawable.ic_league_laliga;
            case "SERIEA":
                return R.drawable.ic_league_seriea;
            case "BUNDESLIGA":
                return R.drawable.ic_league_bundesliga;
            case "LIGUE1":
                return R.drawable.ic_league_ligue1;
            case "SUDAMERICA":
                return R.drawable.ic_league_sudamerica;
            default:
                return R.drawable.ic_league_otros;
        }
    }

    /** Nombre de liga legible para la cabecera de la card. */
    static String leagueLabel(Match match) {
        String liga = match.getLiga() == null ? "" : match.getLiga().trim();
        if (liga.isEmpty()) {
            liga = match.getPais() == null ? "" : match.getPais().trim();
        }
        if (liga.isEmpty()) {
            liga = AgendaScraper.normalizeLeagueCategory(match.getLiga());
        }
        return liga.toUpperCase(Locale.US);
    }

    /**
     * Texto del pie: {@code ● 4 fuentes · ESPN · TNT Sports}.
     * Fuente única de verdad (también lo usa el hero card).
     */
    public static String describeSources(Context ctx, Match match) {
        int count = match.getEffectiveSourceCount();
        String summary = match.getChannelSummary();
        String head;
        if (count <= 0) {
            head = ctx.getString(R.string.sources_none);
        } else if (count == 1) {
            head = ctx.getString(R.string.sources_summary_one);
        } else {
            head = ctx.getString(R.string.sources_summary, count);
        }
        if (summary == null || summary.trim().isEmpty()) {
            return head;
        }
        return ctx.getString(R.string.sources_with_channels, head, summary.trim());
    }

    /** Animación de foco compartida por todos los adapters de la app. */
    static void applyTvFocusEffect(final View view) {
        final float elevation = view.getResources().getDisplayMetrics().density * FOCUS_ELEVATION_DP;
        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                float scale = hasFocus ? FOCUS_SCALE : 1f;
                v.animate()
                        .scaleX(scale)
                        .scaleY(scale)
                        .setDuration(FOCUS_DURATION_MS)
                        .start();
                v.setElevation(hasFocus ? elevation : 0f);
            }
        });
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView local;
        final TextView visitante;
        final TextView hora;
        final TextView liga;
        final ImageView ligaIcon;
        final TextView sources;
        final ImageView escudoLocal;
        final ImageView escudoVisitante;
        Match match;

        ViewHolder(View itemView, final OnMatchClickListener listener) {
            super(itemView);
            local = itemView.findViewById(R.id.textLocal);
            visitante = itemView.findViewById(R.id.textVisitante);
            hora = itemView.findViewById(R.id.textHora);
            liga = itemView.findViewById(R.id.textLiga);
            ligaIcon = itemView.findViewById(R.id.imageLiga);
            sources = itemView.findViewById(R.id.textSources);
            escudoLocal = itemView.findViewById(R.id.imageLocal);
            escudoVisitante = itemView.findViewById(R.id.imageVisitante);
            applyTvFocusEffect(itemView);

            // Un único listener por ViewHolder: cero objetos nuevos en cada bind.
            itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null && match != null) {
                        listener.onMatchClick(match);
                    }
                }
            });
        }
    }
}
