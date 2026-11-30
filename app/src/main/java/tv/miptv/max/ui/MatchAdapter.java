package tv.miptv.max.ui;

import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;


import java.util.ArrayList;
import java.util.List;

import tv.miptv.max.R;
import tv.miptv.max.core.model.Match;

/** TV-friendly card grid adapter. Rows are focusable for D-pad navigation. */
public class MatchAdapter extends RecyclerView.Adapter<MatchAdapter.ViewHolder> {

    public interface OnMatchClickListener {
        void onMatchClick(Match match);
    }

    private final List<Match> matches = new ArrayList<>();
    private final OnMatchClickListener listener;
    private CrestCache crestCache;

    public MatchAdapter(OnMatchClickListener listener) {
        this.listener = listener;
        // RecyclerView.setItemViewCacheSize(6) is applied in MainActivity.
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
        return new ViewHolder(view);
    }

    private void setCrest(android.widget.ImageView view, String team) {
        Bitmap real = crestCache.get(team);
        if (real != null) {
            view.setImageBitmap(real);
        } else {
            view.setImageDrawable(CrestDrawable.create(view.getResources(), team));
        }
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        final Match match = matches.get(position);
        holder.local.setText(match.getLocal());
        holder.visitante.setText(match.getVisitante());
        EcuTime.Info info = EcuTime.clasificar(match.getKickoffIso(), System.currentTimeMillis());
        if (info.estado == EcuTime.Estado.EN_VIVO) {
            holder.hora.setText("● EN VIVO " + info.minuto + "'");
            holder.hora.setTextColor(android.graphics.Color.parseColor("#FF3D3D"));
        } else if (info.estado == EcuTime.Estado.PROXIMO && info.cuenta != null) {
            holder.hora.setText(info.cuenta);
            holder.hora.setTextColor(android.graphics.Color.parseColor("#E8ECF4"));
        } else {
            holder.hora.setText(match.getHora().isEmpty() ? "--:--" : match.getHora() + " ECU");
            holder.hora.setTextColor(android.graphics.Color.parseColor("#E8ECF4"));
        }
        String liga = match.getLiga() == null ? "" : match.getLiga().trim();
        if (liga.isEmpty()) {
            liga = match.getPais() == null ? "OTROS" : match.getPais();
        } else {
            String l = liga.toLowerCase(java.util.Locale.US);
            boolean top = false;
            String[] tops = {"premier", "laliga", "liga", "serie a", "bundesliga",
                    "ligue 1", "champions", "uefa"};
            for (String t : tops) if (l.contains(t)) { top = true; break; }
            if (!top) liga = "OTROS · " + liga;
        }
        holder.liga.setText(liga);

        // Escudo REAL del pack offline si existe; si no, iniciales procedurales.
        if (crestCache == null) {
            crestCache = new CrestCache(holder.itemView.getContext());
        }
        setCrest(holder.escudoLocal, match.getLocal());
        setCrest(holder.escudoVisitante, match.getVisitante());

        holder.itemView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onMatchClick(match);
                }
            }
        });
    }

    @Override
    public int getItemCount() {
        return matches.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView local;
        final TextView visitante;
        final TextView hora;
        final TextView liga;
        final android.widget.ImageView escudoLocal;
        final android.widget.ImageView escudoVisitante;

        ViewHolder(View itemView) {
            super(itemView);
            local = itemView.findViewById(R.id.textLocal);
            visitante = itemView.findViewById(R.id.textVisitante);
            hora = itemView.findViewById(R.id.textHora);
            liga = itemView.findViewById(R.id.textLiga);
            escudoLocal = itemView.findViewById(R.id.imageLocal);
            escudoVisitante = itemView.findViewById(R.id.imageVisitante);
        }
    }
}
