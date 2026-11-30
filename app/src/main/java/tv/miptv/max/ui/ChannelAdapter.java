package tv.miptv.max.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import tv.miptv.max.R;
import tv.miptv.max.core.model.LiveChannel;

/**
 * Grid de canales 24/7 (4 columnas). Mismo "feel" de foco que el grid de
 * partidos: escala 1.04x + glow cian, sin asignar Bitmaps (el monograma es un
 * TextView con GradientDrawable, no una imagen).
 */
public class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.ViewHolder> {

    public interface OnChannelClickListener {
        void onChannelClick(LiveChannel channel);
    }

    private static final int[] MONOGRAM_COLORS = {
            0xFF00E5FF, 0xFF10B981, 0xFF38BDF8, 0xFFFBBF24,
            0xFFA78BFA, 0xFFF472B6, 0xFF34D399, 0xFF60A5FA
    };

    private final List<LiveChannel> channels = new ArrayList<>();
    private final OnChannelClickListener listener;

    public ChannelAdapter(OnChannelClickListener listener) {
        this.listener = listener;
    }

    public void submitList(List<LiveChannel> items) {
        channels.clear();
        if (items != null) {
            channels.addAll(items);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_channel, parent, false);
        view.setFocusable(true);
        view.setClickable(true);
        return new ViewHolder(view, listener);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        final LiveChannel channel = channels.get(position);
        final Context ctx = holder.itemView.getContext();
        final String name = channel.name == null ? "" : channel.name.trim();

        if (!holder.itemView.hasFocus()) {
            holder.itemView.setScaleX(1f);
            holder.itemView.setScaleY(1f);
            holder.itemView.setElevation(0f);
        }

        holder.name.setText(name.isEmpty() ? ctx.getString(R.string.canales_247) : name);
        holder.monogram.setText(monogram(name));

        String category = channel.category == null ? "" : channel.category.trim();
        holder.category.setText(category.isEmpty()
                ? ctx.getString(R.string.channel_category_fallback)
                : category);

        holder.monogram.setTextColor(MONOGRAM_COLORS[Math.abs(hash(name)) % MONOGRAM_COLORS.length]);

        holder.channel = channel;
    }

    @Override
    public int getItemCount() {
        return channels.size();
    }

    /** "ESPN Deportes" -> "ED"; "ESPN" -> "ES". */
    static String monogram(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty()) return "24";
        String[] words = value.split("\\s+");
        if (words.length == 1) {
            String w = words[0];
            if (w.length() >= 2) {
                return w.substring(0, 2).toUpperCase(Locale.US);
            }
            return w.toUpperCase(Locale.US);
        }
        return ("" + words[0].charAt(0) + words[1].charAt(0)).toUpperCase(Locale.US);
    }

    private static int hash(String s) {
        return s == null ? 0 : s.hashCode();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView category;
        final TextView monogram;
        LiveChannel channel;

        ViewHolder(View itemView, final OnChannelClickListener listener) {
            super(itemView);
            name = itemView.findViewById(R.id.textName);
            category = itemView.findViewById(R.id.textCategory);
            monogram = itemView.findViewById(R.id.textMonogram);

            // Monograma: cuadrado redondeado "cristal" con borde sutil.
            float density = itemView.getResources().getDisplayMetrics().density;
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFF1E2C46, 0xFF152238});
            bg.setCornerRadius(12f * density);
            bg.setStroke(Math.max(1, Math.round(density)), 0xFF2A3E5E);
            monogram.setBackground(bg);

            MatchAdapter.applyTvFocusEffect(itemView);

            itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (listener != null && channel != null) {
                        listener.onChannelClick(channel);
                    }
                }
            });
        }
    }
}
