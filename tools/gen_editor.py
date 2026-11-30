#!/usr/bin/env python3
"""Generate activity_editor.xml (portrait base) in two halves to stay under tool limits."""
import os

HERE = os.path.dirname(os.path.abspath(__file__))

part1 = r'''<?xml version="1.0" encoding="utf-8"?>
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/edRoot"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@color/ed_app_background">

    <!-- ============ PORTRAIT (base, width < 600dp) ============ -->
    <LinearLayout
        android:id="@+id/edPortraitRoot"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="vertical">

        <!-- Top bar -->
        <LinearLayout
            android:id="@+id/edTopBarPortrait"
            android:layout_width="match_parent"
            android:layout_height="48dp"
            android:background="@color/ed_panel"
            android:gravity="center_vertical"
            android:orientation="horizontal"
            android:paddingHorizontal="8dp">

            <TextView
                android:id="@+id/edProjectNameP"
                android:layout_width="0dp"
                android:layout_height="wrap_content"
                android:layout_weight="1"
                android:maxLines="1"
                android:ellipsize="end"
                android:paddingHorizontal="4dp"
                android:text="@string/ed_untitled"
                android:textColor="@color/ed_text_primary"
                android:textSize="15sp"
                android:textStyle="bold" />

            <TextView
                android:id="@+id/edSaveStateP"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="4dp"
                android:maxLines="1"
                android:text="@string/ed_saved"
                android:textColor="@color/ed_text_muted"
                android:textSize="11sp" />

            <View
                android:layout_width="8dp"
                android:layout_height="1dp" />

            <Button
                android:id="@+id/edBtnUndoP"
                style="@style/EdIconButton"
                android:text="\u2190" />

            <Button
                android:id="@+id/edBtnRedoP"
                style="@style/EdIconButton"
                android:text="\u2192" />

            <Button
                android:id="@+id/edBtnClippersP"
                style="@style/EdIconButton"
                android:text="@string/ed_clippers" />

            <Button
                android:id="@+id/edBtnExportP"
                style="@style/EdAccentButton"
                android:layout_marginStart="6dp"
                android:text="@string/ed_export" />
        </LinearLayout>

        <View
            android:layout_width="match_parent"
            android:layout_height="1dp"
            android:background="@color/ed_border" />

        <!-- Preview -->
        <FrameLayout
            android:id="@+id/edPreviewFrameP"
            android:layout_width="match_parent"
            android:layout_height="0dp"
            android:layout_weight="1">

            <VideoView
                android:id="@+id/edPreviewP"
                android:layout_width="match_parent"
                android:layout_height="match_parent"
                android:layout_gravity="center" />

            <TextView
                android:id="@+id/edPreviewOverlayP"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_gravity="bottom|start"
                android:layout_margin="8dp"
                android:paddingHorizontal="8dp"
                android:paddingVertical="3dp"
                android:textColor="@color/ed_text_secondary"
                android:textSize="11sp"
                android:visibility="gone" />
        </FrameLayout>

        <!-- Transport row -->
        <LinearLayout
            android:id="@+id/edTransportRowP"
            android:layout_width="match_parent"
            android:layout_height="48dp"
            android:background="@color/ed_panel"
            android:gravity="center_vertical"
            android:orientation="horizontal"
            android:paddingHorizontal="8dp">

            <Button
                android:id="@+id/edBtnPlayP"
                style="@style/EdIconButton"
                android:text="@string/ed_play" />

            <Button
                android:id="@+id/edBtnPrevFrameP"
                style="@style/EdIconButton"
                android:layout_marginStart="4dp"
                android:text="\u23EA" />

            <Button
                android:id="@+id/edBtnNextFrameP"
                style="@style/EdIconButton"
                android:layout_marginStart="4dp"
                android:text="\u23E9" />

            <TextView
                android:id="@+id/edTimecodeP"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="8dp"
                android:fontFamily="monospace"
                android:maxLines="1"
                android:text="00:00:00:00"
                android:textColor="@color/ed_text_primary"
                android:textSize="13sp" />

            <TextView
                android:id="@+id/edDurationP"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="4dp"
                android:fontFamily="monospace"
                android:maxLines="1"
                android:text="/ 00:00:00:00"
                android:textColor="@color/ed_text_muted"
                android:textSize="12sp" />

            <View
                android:layout_width="0dp"
                android:layout_height="1dp"
                android:layout_weight="1" />

            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:maxLines="1"
                android:text="@string/ed_speed_label"
                android:textColor="@color/ed_text_secondary"
                android:textSize="12sp" />

            <Spinner
                android:id="@+id/edSpeedSpinnerP"
                style="@style/EdFieldSpinner"
                android:layout_width="wrap_content"
                android:layout_height="36dp"
                android:layout_marginStart="6dp" />

            <Button
                android:id="@+id/edBtnFullscreenP"
                style="@style/EdIconButton"
                android:layout_marginStart="6dp"
                android:text="@string/ed_fullscreen" />
        </LinearLayout>

        <View
            android:layout_width="match_parent"
            android:layout_height="1dp"
            android:background="@color/ed_border" />

        <!-- Tool strip -->
        <HorizontalScrollView
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:overScrollMode="never"
            android:scrollbars="none">

            <LinearLayout
                android:layout_width="wrap_content"
                android:layout_height="48dp"
                android:background="@color/ed_panel"
                android:gravity="center_vertical"
                android:orientation="horizontal"
                android:paddingHorizontal="8dp">

                <Button
                    android:id="@+id/edToolSelect"
                    style="@style/EdToolButton"
                    android:text="@string/ed_tool_select" />

                <Button
                    android:id="@+id/edToolSplit"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_tool_split" />

                <Button
                    android:id="@+id/edToolDelete"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_tool_delete" />

                <Button
                    android:id="@+id/edToolDuplicate"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_tool_duplicate" />

                <Button
                    android:id="@+id/edToolSnap"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_tool_snap" />

                <Button
                    android:id="@+id/edToolRipple"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_tool_ripple" />

                <Button
                    android:id="@+id/edZoomOut"
                    style="@style/EdIconButton"
                    android:layout_marginStart="8dp"
                    android:text="\u2212" />

                <SeekBar
                    android:id="@+id/edZoomSlider"
                    android:layout_width="120dp"
                    android:layout_height="wrap_content"
                    android:layout_marginHorizontal="4dp" />

                <Button
                    android:id="@+id/edZoomIn"
                    style="@style/EdIconButton"
                    android:text="\u002B" />

                <Button
                    android:id="@+id/edZoomFit"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_zoom_fit" />

                <Button
                    android:id="@+id/edBtnAddTrack"
                    style="@style/EdToolButton"
                    android:layout_marginStart="4dp"
                    android:text="@string/ed_add_track" />
            </LinearLayout>
        </HorizontalScrollView>

        <View
            android:layout_width="match_parent"
            android:layout_height="1dp"
            android:background="@color/ed_border" />

        <!-- Timeline -->
        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="0dp"
            android:layout_weight="1"
            android:orientation="horizontal">

            <LinearLayout
                android:id="@+id/edTrackHeaders"
                android:layout_width="128dp"
                android:layout_height="match_parent"
                android:background="@color/ed_panel"
                android:orientation="vertical" />

            <ScrollView
                android:id="@+id/edTimelineScrollV"
                android:layout_width="0dp"
                android:layout_height="match_parent"
                android:fillViewport="true"
                android:scrollbars="none">

                <HorizontalScrollView
                    android:id="@+id/edTimelineScrollH"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:fillViewport="true"
                    android:scrollbars="none">

                    <FrameLayout
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content">

                        <LinearLayout
                            android:id="@+id/edTimelineLanes"
                            android:layout_width="wrap_content"
                            android:layout_height="wrap_content"
                            android:orientation="vertical" />
                    </FrameLayout>
                </HorizontalScrollView>
            </ScrollView>
        </LinearLayout>
    </LinearLayout>

    <!-- ============ LANDSCAPE (width >= 600dp) ============ -->
    <LinearLayout
        android:id="@+id/edLandscapeRoot"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:orientation="vertical"
        android:visibility="gone">
'''

with open(os.path.join(HERE, "editor_part1.xml"), "w") as f:
    f.write(part1)
print("part1 written", len(part1))
PYEOF_CREATED = 'edited'
