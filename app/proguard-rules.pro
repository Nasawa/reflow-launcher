# R8 rules for release builds. kotlinx.serialization ships its own consumer rules;
# the codec works on JsonElement trees, so no model classes need keeping.
# Keep line numbers for readable crash traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# #428: after Forget or Cancel, TalkBack focus goes back to the secret row through the Compose semantics id of that row.
# Both accessors are Kotlin-internal, so AccessibilityFocus.kt calls them by reflection; R8 must keep their names.
-keep,allowshrinking class androidx.compose.ui.node.DelegatableNodeKt {
    androidx.compose.ui.node.LayoutNode requireLayoutNode(androidx.compose.ui.node.DelegatableNode);
}
-keep,allowshrinking class androidx.compose.ui.node.LayoutNode {
    int getSemanticsId();
    androidx.compose.ui.node.Owner getOwner$ui();
}

# #509 / #510: the exact focused Compose control is read through the focus owner, its listeners and focus target nodes.
# These are Kotlin-internal, so ComposeFocusAccess.kt calls them by reflection; R8 must keep their names. No
# allowshrinking here: R8 cannot see the reflective calls, and would otherwise drop e.g. FocusTargetNode.requestFocus.
-keep class androidx.compose.ui.platform.AndroidComposeView {
    androidx.compose.ui.focus.FocusOwner getFocusOwner();
}
-keep class androidx.compose.ui.focus.FocusOwnerImpl {
    androidx.compose.ui.focus.FocusTargetNode getActiveFocusTargetNode();
    androidx.collection.MutableObjectList getListeners();
}
-keep,allowshrinking interface androidx.compose.ui.focus.FocusListener {
    void onFocusChanged(androidx.compose.ui.focus.FocusTargetNode, androidx.compose.ui.focus.FocusTargetNode);
}
-keep class androidx.compose.ui.focus.FocusTargetNode {
    boolean requestFocus();
}
-keep class androidx.compose.ui.Modifier$Node {
    boolean isAttached();
}
-keep,allowshrinking class androidx.compose.ui.node.LayoutNode {
    androidx.compose.ui.node.LayoutNode getParent$ui();
}
-keep class androidx.collection.MutableObjectList {
    boolean add(java.lang.Object);
}
