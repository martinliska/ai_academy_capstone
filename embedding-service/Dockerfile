FROM python:3.12-slim

WORKDIR /app
# CPU-only torch keeps the image small; use a CUDA base image and the default index for GPUs.
# torchvision comes from the same index so pip picks the build that matches torch (open_clip needs it; a PyPI
# torchvision built for another torch fails with "operator torchvision::nms does not exist").
RUN pip install --no-cache-dir torch torchvision --index-url https://download.pytorch.org/whl/cpu
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

ENV MODEL_NAME=hf-hub:Marqo/marqo-fashionSigLIP \
    DEVICE=cpu \
    HF_HOME=/models
# Download the weights at build time so containers start offline (set PRELOAD=0 to skip).
ARG PRELOAD=1
RUN if [ "$PRELOAD" = "1" ]; then python -c "import open_clip,os; open_clip.create_model_and_transforms(os.environ['MODEL_NAME'])"; fi

COPY app.py .
EXPOSE 8100
CMD ["uvicorn", "app:create_app", "--factory", "--host", "0.0.0.0", "--port", "8100"]
