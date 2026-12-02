import SwiftUI
import WidgetKit

@main
struct AgentWidgetBundle: WidgetBundle {
    var body: some Widget {
        if #available(iOSApplicationExtension 16.2, *) {
            AgentLiveActivityWidget()
            NivoFocusLiveActivityWidget() // nanoMuse: the focus timer on the Lock Screen
        }
    }
}
