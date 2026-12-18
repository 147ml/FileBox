package com.example.filebox;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.*;

public class FileAdapter extends RecyclerView.Adapter<FileAdapter.ViewHolder> {

    /** 一次目录加载最多播放入场动画的条目数：超出的（滚动时才绑定的）直接显示，避免滚动抖动 */
    private static final int MAX_ENTRANCE_ITEMS = 12;

    /** 选中遮罩动效：Material 强调型减速 / 加速，与上下文菜单保持同一套缓动语言 */
    private static final Interpolator MASK_IN = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    private static final Interpolator MASK_OUT = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);
    private static final long DUR_MASK_IN = 180L;
    private static final long DUR_MASK_OUT = 140L;
    /** 被剪切待粘贴的条目整行半透明，提示「已剪切、尚未粘贴」 */
    private static final float CUT_ALPHA = 0.45f;

    private List<File> files = new ArrayList<>();
    private final OnItemClickListener clickListener;
    private final OnItemLongClickListener longClickListener;
    private Set<File> selectedFiles = new HashSet<>();
    /** 被剪切待粘贴的文件集合：与选中态互不干扰，只在 isCut 时非空 */
    private Set<File> cutFiles = new HashSet<>();
    public boolean suppressAnimation = false;

    /** 列表内容变化回调：玻璃采样层需要重录，否则玻璃后面还是旧画面（数据变化不一定伴随滚动） */
    public Runnable onListChanged;

    private RecyclerView recyclerView;

    /** 本次列表加载的入场动画剩余额度。滚动新绑定的条目不再补动画，杜绝滚动期"掉落"抖动 */
    private boolean entrancePending = false;
    private int entranceCount = 0;

    public interface OnItemClickListener { void onItemClick(File file); }

    /** 长按回调：附带被长按的条目视图，供上下文菜单做锚点定位 */
    public interface OnItemLongClickListener { void onItemLongClick(File file, View anchor); }

    public FileAdapter(OnItemClickListener cl, OnItemLongClickListener lcl) {
        this.clickListener = cl; this.longClickListener = lcl;
        setHasStableIds(true);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView rv) {
        super.onAttachedToRecyclerView(rv);
        recyclerView = rv;
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView rv) {
        super.onDetachedFromRecyclerView(rv);
        // 只有当前绑定的 RV 才置空：新旧 RV 交替时，旧 RV detach 不能把新引用清掉
        if (recyclerView == rv) recyclerView = null;
    }

    public void submitList(List<File> list) {
        files = list;
        // 新列表重新入场：只有紧接这次加载绑定出来的条目才播动画
        entrancePending = !suppressAnimation;
        entranceCount = 0;
        notifyDataSetChanged();
        // 延迟一帧（等 RecyclerView 完成布局）再通知玻璃重录；连续刷新时合并成一次
        if (recyclerView != null) {
            if (onListChanged != null) {
                recyclerView.removeCallbacks(onListChanged);
                recyclerView.postDelayed(onListChanged, 24);
            }
            // 入场动画窗口只覆盖首屏绑定：之后滚动新绑定的条目不再补动画，
            // 否则滚到下半屏时新条目还会「从下方掉落」（避免动画跳跃）
            final RecyclerView rv = recyclerView;
            recyclerView.postDelayed(() -> {
                if (recyclerView == rv) entrancePending = false;
            }, 650);
        }
    }

    /**
     * 更新选中集合。
     * <p>这里刻意<b>不</b>调用 {@code notifyItemChanged}：选中态只影响指示条与透明度，
     * 直接改已绑定的 ViewHolder 即可。走 notify 会触发整条重绑，一旦重绑命中入场动画
     * 的条件，长按瞬间条目会再次"掉落"——这正是要消除的抽动来源。</p>
     */
    public void setSelectedFiles(Set<File> s) {
        Set<File> oldSel = new HashSet<>(selectedFiles);
        selectedFiles = s;
        boolean changed = false;
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            boolean wasSel = oldSel.contains(f);
            boolean nowSel = selectedFiles.contains(f);
            if (wasSel != nowSel) {
                changed = true;
                ViewHolder h = holderFor(i);
                if (h != null) {
                    applySelectionVisual(h, nowSel);
                } else {
                    // 不在屏幕内（未绑定/已回收）：等自然绑定时按 selectedFiles 呈现，无需通知
                }
            }
        }
        if (changed) notifyGlassDirty();
    }

    /**
     * 更新被剪切集合。
     * <p>与 {@link #setSelectedFiles} 同理，刻意不调 {@code notifyItemChanged}：只遍历新旧
     * 差集、直接改已绑定条目的透明度，避免触发整条重绑/入场动画造成抽动。</p>
     */
    public void setCutFiles(Set<File> s) {
        Set<File> oldCut = new HashSet<>(cutFiles);
        cutFiles = s == null ? new HashSet<>() : s;
        boolean changed = false;
        for (int i = 0; i < files.size(); i++) {
            File f = files.get(i);
            boolean wasCut = oldCut.contains(f);
            boolean nowCut = cutFiles.contains(f);
            if (wasCut != nowCut) {
                changed = true;
                ViewHolder h = holderFor(i);
                if (h != null) applyCutVisual(h, nowCut);
                // 不在屏幕内（未绑定/已回收）：等自然绑定时按 cutFiles 呈现，无需通知
            }
        }
        if (changed) notifyGlassDirty();
    }

    /** 被剪切待粘贴视觉：整行半透明。 */
    private void applyCutVisual(ViewHolder h, boolean cut) {
        View v = h.itemView;
        // 若入场动画还在途，先停掉：否则它会继续把 alpha 拉回绑定时的旧终点，
        // 半透明/恢复不透明的即时反馈会被动画吞掉
        Object tag = v.getTag();
        if (tag instanceof AnimatorSet && ((AnimatorSet) tag).isRunning()) {
            ((AnimatorSet) tag).cancel();
            v.setTranslationY(0f);
        }
        v.setAlpha(cut ? CUT_ALPHA : 1f);
    }

    /** 选中态变化不产生滚动事件：主动通知玻璃采样层重录，否则玻璃里还是选中前的画面 */
    private void notifyGlassDirty() {
        if (recyclerView == null || onListChanged == null) return;
        recyclerView.removeCallbacks(onListChanged);
        recyclerView.postDelayed(onListChanged, 24);
    }

    public void clearSelection() {
        if (selectedFiles.isEmpty()) return;
        Set<File> oldSel = new HashSet<>(selectedFiles);
        selectedFiles.clear();
        for (File f : oldSel) {
            int i = files.indexOf(f);
            if (i >= 0) {
                ViewHolder h = holderFor(i);
                if (h != null) applySelectionVisual(h, false);
            }
        }
        notifyGlassDirty();
    }

    private ViewHolder holderFor(int position) {
        if (recyclerView == null) return null;
        RecyclerView.ViewHolder vh = recyclerView.findViewHolderForAdapterPosition(position);
        return vh instanceof ViewHolder ? (ViewHolder) vh : null;
    }

    /**
     * 选中态视觉：只改叠加遮罩层的 alpha。
     * <p>遮罩在 layout 里是常驻 VISIBLE、MATCH_PARENT 的浮层，这里不写任何 LayoutParams、
     * 不动 visibility、也不改条目自身的 alpha，所以选中/取消都<b>不会触发 requestLayout</b>，
     * 文件名与图标的位置绝对稳定，不存在跳变。</p>
     * <p>幂等：目标 alpha 已达成且无在途动画时直接返回，避免重复长按/连点时反复重启动画。</p>
     */
    private void applySelectionVisual(ViewHolder h, boolean selected) {
        View mask = h.selectedMask;
        if (mask == null) return;
        // 幂等：目标态没变就不动，避免连续点击/重绑时反复重启动画
        if (h.maskSelected == selected) return;
        h.maskSelected = selected;
        mask.animate().cancel();
        mask.animate()
                .alpha(selected ? 1f : 0f)
                // 不要 withLayer()：硬件层（RenderNode）在玻璃采样「手动 rv.draw()」时
                // 会被画到录制层的错误位置（丢失条目级位移）——表现就是选中任意条目后
                // 顶部玻璃变色。遮罩只是纯色圆角 shape，alpha 动画不需要层。
                .setDuration(selected ? DUR_MASK_IN : DUR_MASK_OUT)
                .setInterpolator(selected ? MASK_IN : MASK_OUT)
                .start();
    }

    @NonNull @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder h, int i) {
        File f = files.get(i);
        h.fileName.setText(f.getName());
        h.fileInfo.setText(f.isDirectory() ? "文件夹" : formatSize(f.length()) + " · " + formatDate(f.lastModified()));
        h.fileIcon.setImageResource(f.isDirectory() ? R.drawable.ic_folder : R.drawable.ic_file);

        applySelectionVisual(h, selectedFiles.contains(f));
        boolean isCut = cutFiles.contains(f);

        // 入场动画：仅目录加载后绑定的前若干条，且 suppress 时跳过
        // 用 adapter position 而不是「已绑定计数」：预取/回收会打乱绑定顺序，
        // 按计数排序时下半屏条目的入场延迟会乱序，看起来是「一片片跳」
        if (!suppressAnimation && entrancePending && i < MAX_ENTRANCE_ITEMS) {
            // 终点 alpha 必须跟剪切态走：否则目录刚加载完动画一结束就把半透明盖回不透明
            animateItem(h.itemView, i, isCut ? CUT_ALPHA : 1f);
            entranceCount++;
        } else {
            // 复位偏移与透明度，避免复用池里带出上一次动画的中间态。
            // 选中态由遮罩层承担；条目 alpha 只表达「被剪切待粘贴」的半透明
            h.itemView.setTranslationY(0f);
            h.itemView.setAlpha(isCut ? CUT_ALPHA : 1f);
        }

        h.itemView.setOnClickListener(v -> {
            // 点击弹缩动画
            v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(80).start())
                    .start();
            clickListener.onItemClick(f);
        });
        h.itemView.setOnLongClickListener(v -> {
            longClickListener.onItemLongClick(f, v);
            return true;
        });
    }

    private void animateItem(View view, int index, float endAlpha) {
        // 用 ObjectAnimator 而非 ViewPropertyAnimator：startDelay 期间属性保持真值，
        // 动画启动那一帧才落到起始值。旧写法先 setAlpha(0) 再等延迟，
        // 若动画在等待/播放中被取消，条目会卡在透明态（列表空白的根因）
        ObjectAnimator alpha = ObjectAnimator.ofFloat(view, "alpha", 0f, endAlpha);
        // 位移 80px→24px、延迟 30ms→18ms：原来的幅度在屏幕下半部视觉太强，
        // 像「条目掉下来又弹回去」
        ObjectAnimator translation = ObjectAnimator.ofFloat(view, "translationY", 24f, 0f);
        AnimatorSet set = new AnimatorSet();
        set.playTogether(alpha, translation);
        set.setDuration(220);
        set.setStartDelay((index % MAX_ENTRANCE_ITEMS) * 18L);
        set.setInterpolator(new DecelerateInterpolator());
        Object prev = view.getTag();
        if (prev instanceof AnimatorSet) ((AnimatorSet) prev).cancel();
        view.setTag(set);
        set.start();
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder h) {
        super.onViewRecycled(h);
        // 回收前取消入场动画并复位，保证复用池中不存在残留的透明/偏移态
        Object tag = h.itemView.getTag();
        if (tag instanceof AnimatorSet) {
            ((AnimatorSet) tag).cancel();
            h.itemView.setTag(null);
        }
        h.itemView.setAlpha(1f);
        h.itemView.setTranslationY(0f);
        h.itemView.setScaleX(1f);
        h.itemView.setScaleY(1f);
        // 遮罩回归未选中基线（alpha=0 常驻 VISIBLE），防止复用池带出选中态
        h.selectedMask.animate().cancel();
        h.selectedMask.setAlpha(0f);
        h.maskSelected = false;
    }

    @Override
    public int getItemCount() { return files.size(); }

    @Override
    public long getItemId(int position) {
        if (position < files.size()) {
            return files.get(position).getAbsolutePath().hashCode();
        }
        return position;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        ImageView fileIcon;
        TextView fileName, fileInfo;
        /** 选中遮罩：叠加层，只改 alpha，不参与布局 */
        View selectedMask;
        /** 遮罩当前目标态：用于幂等判断，避免重复重启动画 */
        boolean maskSelected;
        ViewHolder(View v) {
            super(v);
            fileIcon = v.findViewById(R.id.fileIcon);
            fileName = v.findViewById(R.id.fileName);
            fileInfo = v.findViewById(R.id.fileInfo);
            selectedMask = v.findViewById(R.id.selectedMask);
        }
    }

    private String formatSize(long bytes) {
        String[] u = {"B","KB","MB","GB"}; int i = 0;
        double s = bytes;
        while (s >= 1024 && i < 3) { s /= 1024; i++; }
        return String.format("%.1f %s", s, u[i]);
    }

    private String formatDate(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
    }
}
