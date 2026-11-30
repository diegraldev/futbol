package tv.miptv.max.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;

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

    public MatchAdapter(OnMatchClickListener listener) {
        this.listener = listener;
        // Keep inflated cards alive while scrolling the grid.
        setItemViewCacheSize(6);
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

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        final Match match = matches.get(position);
        holder.local.setText(match.getLocal());
        holder.visitante.setText(match.getVisitante());
        holder.hora.setText(match.getHora().isEmpty()
                ? "EN VIVO" : match.getHora());
        holder.liga.setText(match.getLiga().isEmpty()
                ? match.getPais() : match.getLiga());

        // Bound memory cache: use a small override so Glide doesn't hoard
        // bitmaps on the limited-memory Fire TV Stick.
        Glide.with(holder.itemView.getContext())
                .load(R.drawable.ic_match_placeholder)
                .override(160, 90)
                .into(holder.logo);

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
        final android.widget.ImageView logo;

        ViewHolder(View itemView) {
            super(itemView);
            local = itemView.findViewById(R.id.textLocal);
            visitante = itemView.findViewById(R.id.textVisitante);
            hora = itemView.findViewById(R.id.textHora);
            liga = itemView.findViewById(R.id.textLiga);
            logo = itemView.findViewById(R.id.imageLogo);
        }
    }
}
