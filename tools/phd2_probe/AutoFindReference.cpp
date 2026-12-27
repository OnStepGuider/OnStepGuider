// Minimal headless adapters for phd2_autofind_compare.py. No selection math here.
// The generated include contains the verified PHD2 functions, unmodified.
#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <set>
#include <string>
#include <vector>
using namespace std;
#define wxMax std::max
#define wxMin std::min
#define ERROR_INFO(x) string(x)
#define POSSIBLY_UNUSED(x) ((void)x)
#define Write(...) ignore()
struct { void ignore() {} void AddLine(const char*) {} } Debug;
using wxString = string;
using wxByte = unsigned char;
struct wxBusyCursor {};
struct wxPoint { int x,y; wxPoint() = default; wxPoint(int a,int b):x(a),y(b){} };
struct wxSize {
    int w,h;
    wxSize(int a=256,int b=192):w(a),h(b){}
    int GetWidth()const{return w;} int GetHeight()const{return h;}
};
struct wxRect {
    int x,y,width,height;
    wxRect(int a=0,int b=0,int w=0,int h=0):x(a),y(b),width(w),height(h){}
    explicit wxRect(wxSize s):wxRect(0,0,s.w,s.h){}
    int GetWidth()const{return width;} int GetHeight()const{return height;}
    int GetX()const{return x;} int GetY()const{return y;}
    int GetLeft()const{return x;} int GetRight()const{return x+width-1;}
    int GetTop()const{return y;} int GetBottom()const{return y+height-1;}
    bool IsEmpty()const{return width<=0 || height<=0;}
    void Intersect(wxRect r) {
        int right=min(GetRight(),r.GetRight()),bottom=min(GetBottom(),r.GetBottom());
        x=max(x,r.x); y=max(y,r.y);
        width=right+1-x; height=bottom+1-y;
    }
};
struct usImage {
    wxSize Size;
    wxRect Subframe;
    unsigned int NPixels=256*192;
    unsigned short ImageData[256*192],Pedestal=0;
    int BitsPerPixel;
    bool Init(wxSize s){return s.w!=256 || s.h!=192;}
    void Clear(){memset(ImageData,0,sizeof ImageData);}
    void CopyFrom(const usImage& other){*this=other;}
    void SwapImageData(usImage& other){std::swap(ImageData,other.ImageData);}
};
void Median3(unsigned short*,const unsigned short*,const wxSize&,const wxRect&);
struct PHD_Point {
    double X,Y;
    PHD_Point(double x=0,double y=0):X(x),Y(y){}
    void SetXY(double x,double y){X=x;Y=y;}
    bool IsValid()const{return isfinite(X)&&isfinite(Y);}
    double Distance(const PHD_Point& p)const{return hypot(p.X-X,p.Y-Y);}
    PHD_Point operator-(const PHD_Point& p)const{return {X-p.X,Y-p.Y};}
};
enum StarFindLogType { QUIET, FIND_LOGGING_VERBOSE };
struct Star: PHD_Point {
    enum FindResult {STAR_OK,STAR_ERROR,STAR_LOWMASS,STAR_LOWSNR,STAR_LOWHFD,STAR_HIHFD,STAR_SATURATED};
    enum FindMode { FIND_CENTROID,FIND_PEAK };
    unsigned short PeakVal=0;
    double Mass=0, SNR=0, HFD=0;
    FindResult m_lastFindResult=STAR_ERROR;
    static bool WasFound(FindResult);
    bool WasFound()const{return WasFound(m_lastFindResult);}
    FindResult GetError()const{return m_lastFindResult;}
    bool Find(const usImage*,int,int,int,FindMode,double,double,unsigned short,StarFindLogType);
};
struct GuideStar: Star {
    PHD_Point referencePoint, offsetFromPrimary;
    bool AutoFind(const usImage&,int,int,const wxRect&,vector<GuideStar>&,int);
};
struct Settings {
    int downsample=1;
    Settings* pGuider=this;
    int GetAutoSelDownsample()const{return downsample;}
    double GetCameraPixelScale()const{return 1.0;}
    double GetMinStarHFD()const{return 1.5;}
    double GetMaxStarHFD()const{return 10;}
    double GetAFMinStarSNR()const{return 6;}
    bool IsSaturationByADU()const{return true;}
    unsigned short limit=65535;
    unsigned short GetSaturationADU()const{return limit;}
    void SetSaturationByADU(bool,unsigned short n){limit=n;}
} settings, *pFrame=&settings, *pCamera=&settings;

#include "autofind.inc"

int main(int argc,char** argv) {
    ifstream in(argv[1],ios::binary);
    cout << setprecision(17);
    for(int bits;(bits=in.get())!=EOF;) {
        settings.downsample=in.get();
        int search=in.get(), extra=in.get(), count=in.get();
        usImage frame;
        frame.BitsPerPixel=bits==8?8:16;
        int shift=bits==8?0:16-bits;
        settings.limit=((1U<<bits)-1)<<shift;
        for(auto& p:frame.ImageData) {
            int v=in.get();
            if(bits>8) v+=256*in.get();
            if(!in) return 2;
            p=v<<shift;
        }
        GuideStar target;
        vector<GuideStar> stars;
        bool found=target.AutoFind(frame,extra,search,wxRect(),stars,count);
        if(found!=!stars.empty()) return 3;
        for(const auto& s:stars) cout << s.X << "," << s.Y << "," << (s.GetError()==Star::STAR_SATURATED)
            << "," << target.X << "," << target.Y << "," << s.PeakVal << " ";
        cout << "\n";
    }
}
