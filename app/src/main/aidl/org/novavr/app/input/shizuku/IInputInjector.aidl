// NovaVR - Shizuku user service contract (runs as the shell uid).
// SPDX-License-Identifier: GPL-3.0-or-later
package org.novavr.app.input.shizuku;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

interface IInputInjector {
    /** Called by Shizuku when the service is unbound. */
    void destroy() = 16777114;

    /** uid of the service process (2000 = shell). */
    int uid() = 1;

    /**
     * Injects a mouse MotionEvent at display coordinates (x, y).
     * action: MotionEvent action; buttonState / actionButton: MotionEvent button flags.
     * Returns false if the system rejected the event.
     */
    boolean injectMouse(int action, float x, float y, int buttonState, int actionButton,
            float vScroll, float hScroll, long downTime) = 2;

    /** Injects a key event (goes to the focused window, or is handled by the system). */
    boolean injectKey(int action, int keyCode, int metaState) = 3;

    /** Adds NovaVR's accessibility service to the enabled list. Returns an error or null. */
    String enableAccessibilityService(String flattenedComponent) = 4;

    /** Creates an Android display that draws into the surface. Returns its id, or -1. */
    int openDisplay(in Surface surface, int width, int height, int dpi) = 5;

    void closeDisplay(int displayId) = 6;

    /** Starts an activity on one of these displays. Returns an error or null. */
    String launch(int displayId, String flattenedComponent) = 7;

    /** Touch at display coordinates; action is a MotionEvent action. */
    boolean touch(int displayId, int action, float x, float y, long downTime) = 8;

    boolean scroll(int displayId, float x, float y, float vertical) = 9;

    /** Passes on what a controller or keyboard sent to ShineView. */
    boolean forwardKey(int displayId, in KeyEvent event) = 10;
    boolean forwardMotion(int displayId, in MotionEvent event) = 11;

    /** Types text; false if it has characters that no key produces. */
    boolean typeText(int displayId, String text) = 12;

    /** Whether an app is still open on the display. */
    boolean hasApp(int displayId) = 13;

    /** Gives controller and keyboard back to the phone's own display. */
    void focusMainDisplay() = 14;
}
